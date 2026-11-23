"""Compare two versions of an OpenAPI spec and list what changed, one entry per endpoint and field.

Pure code, no database. The rules follow one idea: a change is breaking when the API now **accepts less** in a
request, or can **return more** (other types, null) in a response, than client code was written against.

| What changed | Request side | Response side |
|---|---|---|
| Endpoint removed | breaking | |
| Endpoint added | additive | |
| Field or parameter removed | breaking | breaking |
| Field or parameter added | breaking if required, else additive | additive |
| Optional field becomes required | breaking | (ignored) |
| Type no longer accepted / new type returned | breaking | breaking |
| No longer accepts null / can now be null | breaking | breaking |
| Allowed values removed | breaking | (ignored) |
| Allowed values added | additive | additive |
| Marked deprecated (see below) | deprecation | deprecation |
| Success status code replaced (no 2xx code kept) | | breaking |

Deprecation markers read: `deprecated: true`, GitHub's `x-github.removalDate` on endpoints (used as the effective
date), OpenAI's `x-openai-enum-deprecations` (the date is read from its message), and Google Discovery's
`enumDeprecated` (converted by discovery.py).

Noise rules (vendor specs change wording far more often than behaviour, `research/vendor-sources.md`):
descriptions, summaries, titles, examples, `format` and `x-*` extensions are never compared; key and list order are
ignored; `enum: [x]` equals `const: x`; `nullable: true`, `type: [..., "null"]`, `anyOf [X, {type: null}]` and
`null` in an enum all mean the same; renamed path parameters (`/a/{id}` to `/a/{customer}`) are the same endpoint.
Wording-only edits therefore produce no change at all. `docs_only` changes come from changelogs, not from specs.
"""

import json
import re
from dataclasses import dataclass, field
from datetime import date
from typing import Any, Literal

ChangeType = Literal["breaking", "deprecation", "additive", "docs_only"]
Side = Literal["old", "new"]
Direction = Literal["request", "response"]

# The methods the api_change_endpoints table accepts. `trace` is not used by the vendors we watch.
METHODS = ("get", "put", "post", "delete", "patch", "head", "options")
# Preferred request body media types: JSON APIs, then Stripe's form-encoded bodies, then file uploads.
REQUEST_MEDIA = ("application/json", "application/x-www-form-urlencoded", "multipart/form-data")
MAX_DEPTH = 40
_DATE = re.compile(r"\b(\d{4}-\d{2}-\d{2})\b")
_PATH_PARAM = re.compile(r"\{[^}]*\}")


@dataclass(frozen=True)
class SpecChange:
    """One change to one endpoint. `field` is like `response.rate`, `request.permission` or `query.per_page`."""

    rule: str
    change_type: ChangeType
    method: str  # upper case
    path: str  # as written in the spec version the evidence comes from
    field: str | None
    summary: str
    quote: str  # the spec fragment, serialised as JSON, not cut (storage cuts it)
    quote_side: Side  # which snapshot the quote comes from
    pointer: str  # JSON pointer to the quoted fragment in that snapshot
    effective_date: date | None = None


@dataclass(frozen=True)
class _Found:
    """A change found inside a schema, relative to that schema. The endpoint is attached later."""

    rule: str
    change_type: ChangeType
    field: str  # relative path, "" is the schema itself
    what: str
    quote: str
    quote_side: Side
    pointer: str
    effective_date: date | None = None


@dataclass
class _Shape:
    """A schema reduced to what the rules compare."""

    types: frozenset[str] = frozenset()  # empty means any or unknown
    nullable: bool = False
    enum: frozenset[str] | None = None  # JSON-encoded values
    properties: dict[str, tuple[Any, str]] = field(default_factory=dict)  # name -> (raw node, pointer)
    required: frozenset[str] = frozenset()
    items: tuple[Any, str] | None = None
    variants: list[tuple[Any, str]] = field(default_factory=list)  # anyOf/oneOf branches other than null
    deprecated: bool = False
    enum_deprecations: dict[str, str] = field(default_factory=dict)


class _Doc:
    def __init__(self, root: Any) -> None:
        self.root = root

    def lookup(self, pointer: str) -> Any:
        node = self.root
        for part in pointer.lstrip("/").split("/"):
            part = part.replace("~1", "/").replace("~0", "~")
            if isinstance(node, dict) and part in node:
                node = node[part]
            elif isinstance(node, list) and part.isdigit() and int(part) < len(node):
                node = node[int(part)]
            else:
                return None
        return node

    def resolve(self, node: Any, pointer: str) -> tuple[Any, str, str | None]:
        """Follow local `$ref`s. Returns the node, its pointer, and the last ref followed (None if none)."""
        ref = None
        for _ in range(20):
            target = node.get("$ref") if isinstance(node, dict) else None
            if not isinstance(target, str) or not target.startswith("#/"):
                break
            ref, pointer = target, target[1:]
            node = self.lookup(pointer)
            if node is None:
                return {}, pointer, ref
        return node, pointer, ref


def _escape(token: str) -> str:
    return token.replace("~", "~0").replace("/", "~1")


def _quote(name: str | None, node: Any) -> str:
    text = json.dumps(node, ensure_ascii=False)
    return f'"{name}": {text}' if name is not None else text


def _join(prefix: str, sub: str) -> str:
    if not prefix:
        return sub
    if not sub:
        return prefix
    return prefix + sub if sub.startswith("[]") else f"{prefix}.{sub}"


def _date_in(text: object) -> date | None:
    match = _DATE.search(str(text))
    if not match:
        return None
    try:
        return date.fromisoformat(match.group(1))
    except ValueError:
        return None


def _flag(node: Any) -> bool:
    return isinstance(node, dict) and node.get("deprecated") is True


def _is_null_schema(node: Any) -> bool:
    if not isinstance(node, dict):
        return False
    return node.get("type") == "null" or node.get("type") == ["null"] or node.get("enum") == [None]


class _Differ:
    def __init__(self, old: Any, new: Any) -> None:
        self.old, self.new = _Doc(old), _Doc(new)
        self._cache: dict[tuple[str, str, Direction], list[_Found]] = {}
        self._active: set[tuple[str, str, Direction]] = set()

    # ---- schemas -------------------------------------------------------------------------------------------

    def shape(self, doc: _Doc, node: Any, pointer: str, depth: int = 0) -> _Shape:
        node, pointer, _ = doc.resolve(node, pointer)
        shape = _Shape()
        if not isinstance(node, dict) or depth > MAX_DEPTH:
            return shape

        raw_type = node.get("type")
        types = set(raw_type) if isinstance(raw_type, list) else ({raw_type} if isinstance(raw_type, str) else set())
        nullable = node.get("nullable") is True or "null" in types
        types.discard("null")

        values: list[Any] | None = None
        if isinstance(node.get("enum"), list):
            values = list(node["enum"])
        elif "const" in node:
            values = [node["const"]]
        if values is not None:
            if None in values:
                nullable = True
            shape.enum = frozenset(json.dumps(v, sort_keys=True) for v in values if v is not None)

        props = node.get("properties")
        if isinstance(props, dict):
            for name, sub in props.items():
                shape.properties[name] = (sub, f"{pointer}/properties/{_escape(name)}")
        req = node.get("required")
        required = set(req) if isinstance(req, list) else set()
        if "items" in node and isinstance(node["items"], dict):
            shape.items = (node["items"], f"{pointer}/items")
        shape.deprecated = node.get("deprecated") is True
        deps = node.get("x-openai-enum-deprecations")
        if isinstance(deps, dict):
            shape.enum_deprecations = {
                json.dumps(k, sort_keys=True): json.dumps(v, ensure_ascii=False) for k, v in deps.items()
            }
        # Google Discovery's enumDeprecated, as converted by discovery.py: a list of deprecated values.
        flagged = node.get("x-driftline-enum-deprecated")
        if isinstance(flagged, list):
            for value in flagged:
                shape.enum_deprecations.setdefault(json.dumps(value, sort_keys=True), "deprecated")

        # allOf: the parts together form one object.
        for i, part in enumerate(node.get("allOf") or []):
            sub = self.shape(doc, part, f"{pointer}/allOf/{i}", depth + 1)
            types |= sub.types if not types else set()
            nullable = nullable or sub.nullable
            for name, entry in sub.properties.items():
                shape.properties.setdefault(name, entry)
            required |= sub.required
            shape.items = shape.items or sub.items
            shape.enum = shape.enum if shape.enum is not None else sub.enum
            shape.variants += sub.variants

        # anyOf / oneOf: null branches mean nullable. A single remaining branch is the schema itself.
        for key in ("anyOf", "oneOf"):
            branches = node.get(key)
            if not isinstance(branches, list):
                continue
            real = []
            for i, branch in enumerate(branches):
                branch_ptr = f"{pointer}/{key}/{i}"
                resolved, _, _ = doc.resolve(branch, branch_ptr)
                if _is_null_schema(resolved):
                    nullable = True
                else:
                    real.append((branch, branch_ptr))
            if len(real) == 1 and not shape.properties and not types:
                sub = self.shape(doc, real[0][0], real[0][1], depth + 1)
                types, nullable = set(sub.types), nullable or sub.nullable
                shape.properties, shape.items, shape.variants = dict(sub.properties), sub.items, list(sub.variants)
                shape.enum = shape.enum if shape.enum is not None else sub.enum
                required |= sub.required
                shape.deprecated = shape.deprecated or sub.deprecated
                shape.enum_deprecations = shape.enum_deprecations or sub.enum_deprecations
            else:
                shape.variants += real

        shape.types, shape.nullable, shape.required = frozenset(types), nullable, frozenset(required)
        return shape

    def schema(self, o: Any, o_ptr: str, n: Any, n_ptr: str, direction: Direction, depth: int = 0) -> list[_Found]:
        if depth > MAX_DEPTH:
            return []
        found: list[_Found] = []
        # `deprecated` written next to a `$ref` belongs to this use of the schema, not to the schema itself.
        if _flag(n) and not _flag(o):
            found.append(_Found("deprecated", "deprecation", "", "deprecated", _quote(None, n), "new", n_ptr))

        _, o_res_ptr, o_ref = self.old.resolve(o, o_ptr)
        _, n_res_ptr, n_ref = self.new.resolve(n, n_ptr)
        key = (o_ref, n_ref, direction) if o_ref and n_ref else None
        if key is not None:
            cached = self._cache.get(key)
            if cached is not None:
                return found + cached
            if key in self._active:  # a schema that contains itself: already being compared further up
                return found
            self._active.add(key)
        try:
            body = self._schema_body(o, o_ptr, n, n_ptr, direction, depth)
        finally:
            if key is not None:
                self._active.discard(key)
        if key is not None:
            self._cache[key] = body
        return found + body

    def _schema_body(self, o: Any, o_ptr: str, n: Any, n_ptr: str, direction: Direction, depth: int) -> list[_Found]:
        old, new = self.shape(self.old, o, o_ptr), self.shape(self.new, n, n_ptr)
        o_node, o_ptr, _ = self.old.resolve(o, o_ptr)
        n_node, n_ptr, _ = self.new.resolve(n, n_ptr)
        request = direction == "request"
        out: list[_Found] = []

        def add(rule: str, kind: ChangeType, what: str, side: Side = "new", when: date | None = None) -> None:
            node, ptr = (n_node, n_ptr) if side == "new" else (o_node, o_ptr)
            out.append(_Found(rule, kind, "", what, _quote(None, node), side, ptr, when))

        if old.types and new.types:
            gone, came = sorted(old.types - new.types), sorted(new.types - old.types)
            if request and gone:
                add("type_narrowed", "breaking", f"no longer accepts type {', '.join(gone)}")
            if not request and came:
                add("type_changed", "breaking", f"can now be of type {', '.join(came)}")
        if request and old.nullable and not new.nullable:
            add("null_not_accepted", "breaking", "no longer accepts null")
        if not request and new.nullable and not old.nullable:
            add("now_nullable", "breaking", "can now be null")

        if old.enum is not None and new.enum is not None:
            gone, came = sorted(old.enum - new.enum), sorted(new.enum - old.enum)
            if request and gone:
                add("enum_value_removed", "breaking", f"no longer accepts {', '.join(gone)}")
            if came:
                add("enum_value_added", "additive", f"{'accepts' if request else 'can return'} {', '.join(came)}")
        elif request and old.enum is None and new.enum is not None and old.types:
            add("enum_restricted", "breaking", f"now only accepts {', '.join(sorted(new.enum))}")

        if new.deprecated and not old.deprecated:
            add("deprecated", "deprecation", "deprecated")
        for value, message in new.enum_deprecations.items():
            if old.enum_deprecations.get(value) != message:
                add(
                    "enum_value_deprecated",
                    "deprecation",
                    f"value {value} deprecated: {message}",
                    when=_date_in(message),
                )

        for name in sorted(old.properties.keys() - new.properties.keys()):
            sub, ptr = old.properties[name]
            out.append(_Found("field_removed", "breaking", name, "removed", _quote(name, sub), "old", ptr))
        for name in sorted(new.properties.keys() - old.properties.keys()):
            sub, ptr = new.properties[name]
            if request and name in new.required:
                out.append(
                    _Found("required_field_added", "breaking", name, "added as required", _quote(name, sub), "new", ptr)
                )
            else:
                out.append(_Found("field_added", "additive", name, "added", _quote(name, sub), "new", ptr))
        for name in sorted(old.properties.keys() & new.properties.keys()):
            (o_sub, o_sub_ptr), (n_sub, n_sub_ptr) = old.properties[name], new.properties[name]
            if request and name in new.required and name not in old.required:
                out.append(
                    _Found(
                        "field_now_required", "breaking", name, "is now required", _quote(name, n_sub), "new", n_sub_ptr
                    )
                )
            for f in self.schema(o_sub, o_sub_ptr, n_sub, n_sub_ptr, direction, depth + 1):
                out.append(_relocate(f, name))

        if old.items and new.items:
            for f in self.schema(*old.items, *new.items, direction, depth + 1):
                out.append(_relocate(f, "[]"))

        out += self._variants(old, new, direction, depth)
        return out

    def _variants(self, old: _Shape, new: _Shape, direction: Direction, depth: int) -> list[_Found]:
        def keyed(doc: _Doc, variants: list[tuple[Any, str]]) -> dict[str, tuple[Any, str]]:
            result: dict[str, tuple[Any, str]] = {}
            for node, ptr in variants:
                _, _, ref = doc.resolve(node, ptr)
                if ref:
                    k = "ref:" + ref.rsplit("/", 1)[-1]
                else:
                    s = self.shape(doc, node, ptr, MAX_DEPTH)  # shallow: only the type matters for matching
                    k = "type:" + ",".join(sorted(s.types)) if s.types else "any"
                result.setdefault(k, (node, ptr))
            return result

        o, n = keyed(self.old, old.variants), keyed(self.new, new.variants)
        out: list[_Found] = []
        request = direction == "request"
        for k in sorted(o.keys() - n.keys()):
            if request:
                node, ptr = o[k]
                out.append(
                    _Found(
                        "variant_removed",
                        "breaking",
                        "",
                        f"no longer accepts the {k} shape",
                        _quote(None, node),
                        "old",
                        ptr,
                    )
                )
        for k in sorted(n.keys() - o.keys()):
            node, ptr = n[k]
            what = f"accepts a new {k} shape" if request else f"can return a new {k} shape"
            out.append(_Found("variant_added", "additive", "", what, _quote(None, node), "new", ptr))
        for k in sorted(o.keys() & n.keys()):
            out += self.schema(*o[k], *n[k], direction, depth + 1)
        return out

    # ---- operations ------------------------------------------------------------------------------------------

    def operations(self, doc: _Doc) -> dict[tuple[str, str], tuple[str, str, Any, list[Any]]]:
        """(normalised path, method) -> (path, pointer, operation, path-level parameters)."""
        result: dict[tuple[str, str], tuple[str, str, Any, list[Any]]] = {}
        paths = doc.root.get("paths") if isinstance(doc.root, dict) else None
        if not isinstance(paths, dict):
            return result
        for path, item in paths.items():
            item_ptr = f"/paths/{_escape(path)}"
            item, item_ptr, _ = doc.resolve(item, item_ptr)
            if not isinstance(item, dict):
                continue
            params = item.get("parameters")
            shared: list[Any] = params if isinstance(params, list) else []
            for method in METHODS:
                op = item.get(method)
                if isinstance(op, dict):
                    norm = _PATH_PARAM.sub("{}", path)
                    result[(norm, method)] = (path, f"{item_ptr}/{method}", op, shared)
        return result

    def parameters(self, doc: _Doc, op: Any, op_ptr: str, shared: list[Any], path: str) -> dict[str, tuple[Any, str]]:
        """`in.name` -> (parameter, pointer). Operation-level parameters override path-level ones."""
        result: dict[str, tuple[Any, str]] = {}
        sources = [(shared, f"/paths/{_escape(path)}/parameters"), (op.get("parameters") or [], f"{op_ptr}/parameters")]
        for params, base in sources:
            if not isinstance(params, list):
                continue
            for i, param in enumerate(params):
                param, ptr, _ = doc.resolve(param, f"{base}/{i}")
                if isinstance(param, dict) and isinstance(param.get("name"), str) and param.get("in") != "path":
                    location = param.get("in", "query")
                    name = param["name"].lower() if location == "header" else param["name"]
                    result[f"{location}.{name}"] = (param, ptr)
        return result

    def diff(self) -> list[SpecChange]:
        old_ops, new_ops = self.operations(self.old), self.operations(self.new)
        changes: list[SpecChange] = []

        def summary_of(op: Any) -> Any:
            """Enough of the operation to recognise it. The whole operation when it names nothing."""
            named = {k: op[k] for k in ("operationId", "summary", "deprecated") if k in op}
            return named or op

        for key in sorted(old_ops.keys() - new_ops.keys()):
            path, ptr, op, _ = old_ops[key]
            method = key[1].upper()
            changes.append(
                SpecChange(
                    "endpoint_removed",
                    "breaking",
                    method,
                    path,
                    None,
                    f"{method} {path}: endpoint removed",
                    _quote(key[1], summary_of(op)),
                    "old",
                    ptr,
                )
            )
        for key in sorted(new_ops.keys() - old_ops.keys()):
            path, ptr, op, _ = new_ops[key]
            method = key[1].upper()
            changes.append(
                SpecChange(
                    "endpoint_added",
                    "additive",
                    method,
                    path,
                    None,
                    f"{method} {path}: endpoint added",
                    _quote(key[1], summary_of(op)),
                    "new",
                    ptr,
                )
            )
        for key in sorted(old_ops.keys() & new_ops.keys()):
            changes += self.operation(old_ops[key], new_ops[key], key[1].upper())

        # One spec edit is one change per endpoint. A schema reused at many depths (Stripe nests expandable objects
        # inside each other) would otherwise be reported once for every route to it. Keep the shortest field path.
        unique: dict[tuple[str, str, str, str, Side], SpecChange] = {}
        for change in changes:
            where = (change.rule, change.method, change.path, change.pointer, change.quote_side)
            kept = unique.get(where)
            if kept is None or _field_len(change.field) < _field_len(kept.field):
                unique[where] = change
        return sorted(unique.values(), key=lambda c: (c.path, c.method, _field_len(c.field), c.field or "", c.rule))

    def operation(
        self, old: tuple[str, str, Any, list[Any]], new: tuple[str, str, Any, list[Any]], method: str
    ) -> list[SpecChange]:
        _, o_ptr, o_op, o_shared = old
        path, n_ptr, n_op, n_shared = new
        found: list[_Found] = []

        o_removal, n_removal = _github_removal(o_op), _github_removal(n_op)
        if _flag(n_op) and (not _flag(o_op) or n_removal != o_removal):
            what = f"deprecated, removal on {n_removal}" if n_removal else "deprecated"
            quote = {k: n_op[k] for k in ("operationId", "deprecated", "x-github") if k in n_op}
            found.append(
                _Found(
                    "endpoint_deprecated",
                    "deprecation",
                    "",
                    what,
                    _quote(method.lower(), quote),
                    "new",
                    n_ptr,
                    _date_in(n_removal) if n_removal else None,
                )
            )

        o_params = self.parameters(self.old, o_op, o_ptr, o_shared, old[0])
        n_params = self.parameters(self.new, n_op, n_ptr, n_shared, path)
        for name in sorted(o_params.keys() - n_params.keys()):
            param, ptr = o_params[name]
            found.append(_Found("parameter_removed", "breaking", name, "removed", _quote(None, param), "old", ptr))
        for name in sorted(n_params.keys() - o_params.keys()):
            param, ptr = n_params[name]
            if param.get("required") is True:
                found.append(
                    _Found(
                        "required_parameter_added",
                        "breaking",
                        name,
                        "added as required",
                        _quote(None, param),
                        "new",
                        ptr,
                    )
                )
            else:
                found.append(_Found("parameter_added", "additive", name, "added", _quote(None, param), "new", ptr))
        for name in sorted(o_params.keys() & n_params.keys()):
            (op_, op_ptr), (np_, np_ptr) = o_params[name], n_params[name]
            if np_.get("required") is True and op_.get("required") is not True:
                found.append(
                    _Found(
                        "parameter_now_required", "breaking", name, "is now required", _quote(None, np_), "new", np_ptr
                    )
                )
            if _flag(np_) and not _flag(op_):
                found.append(
                    _Found("parameter_deprecated", "deprecation", name, "deprecated", _quote(None, np_), "new", np_ptr)
                )
            if "schema" in op_ and "schema" in np_:
                for f in self.schema(op_["schema"], f"{op_ptr}/schema", np_["schema"], f"{np_ptr}/schema", "request"):
                    found.append(_relocate(f, name))

        found += self.request_body(o_op, o_ptr, n_op, n_ptr)
        found += self.responses(o_op, o_ptr, n_op, n_ptr)
        return [_attach(f, method, path) for f in found]

    def request_body(self, o_op: Any, o_ptr: str, n_op: Any, n_ptr: str) -> list[_Found]:
        o_body, o_body_ptr, _ = self.old.resolve(o_op.get("requestBody"), f"{o_ptr}/requestBody")
        n_body, n_body_ptr, _ = self.new.resolve(n_op.get("requestBody"), f"{n_ptr}/requestBody")
        out: list[_Found] = []
        if not isinstance(n_body, dict):
            if isinstance(o_body, dict):
                out.append(
                    _Found(
                        "request_body_removed",
                        "breaking",
                        "request",
                        "removed",
                        _quote(None, o_body),
                        "old",
                        o_body_ptr,
                    )
                )
            return out
        if not isinstance(o_body, dict):
            required = n_body.get("required") is True
            out.append(
                _Found(
                    "request_body_added",
                    "breaking" if required else "additive",
                    "request",
                    "added as required" if required else "added",
                    _quote(None, n_body),
                    "new",
                    n_body_ptr,
                )
            )
            return out
        if n_body.get("required") is True and o_body.get("required") is not True:
            out.append(
                _Found(
                    "request_body_now_required",
                    "breaking",
                    "request",
                    "is now required",
                    _quote(None, n_body),
                    "new",
                    n_body_ptr,
                )
            )
        o_media = _pick_media(o_body, REQUEST_MEDIA)
        n_media = _pick_media(n_body, REQUEST_MEDIA, prefer=o_media[0] if o_media else None)
        if o_media and n_media:
            (_, o_schema, o_schema_ptr), (_, n_schema, n_schema_ptr) = (
                _media_schema(o_body, o_body_ptr, o_media[0]),
                _media_schema(n_body, n_body_ptr, n_media[0]),
            )
            if o_schema is not None and n_schema is not None:
                for f in self.schema(o_schema, o_schema_ptr, n_schema, n_schema_ptr, "request"):
                    out.append(_relocate(f, "request"))
        return out

    def responses(self, o_op: Any, o_ptr: str, n_op: Any, n_ptr: str) -> list[_Found]:
        o_resp, n_resp = o_op.get("responses"), n_op.get("responses")
        if not isinstance(o_resp, dict) or not isinstance(n_resp, dict):
            return []
        o_codes = {str(c) for c in o_resp if str(c).startswith("2")}
        n_codes = {str(c) for c in n_resp if str(c).startswith("2")}
        out: list[_Found] = []
        if o_codes and n_codes and not (o_codes & n_codes):
            what = f"success status changed from {', '.join(sorted(o_codes))} to {', '.join(sorted(n_codes))}"
            out.append(
                _Found(
                    "success_status_changed",
                    "breaking",
                    "response",
                    what,
                    _quote(None, sorted(n_codes)),
                    "new",
                    f"{n_ptr}/responses",
                )
            )
        for code in sorted(o_codes & n_codes):
            o_r, o_r_ptr, _ = self.old.resolve(o_resp[code], f"{o_ptr}/responses/{_escape(code)}")
            n_r, n_r_ptr, _ = self.new.resolve(n_resp[code], f"{n_ptr}/responses/{_escape(code)}")
            if not isinstance(o_r, dict) or not isinstance(n_r, dict):
                continue
            o_media = _pick_media(o_r, ("application/json",))
            n_media = _pick_media(n_r, ("application/json",), prefer=o_media[0] if o_media else None)
            if not o_media or not n_media:
                continue
            _, o_schema, o_schema_ptr = _media_schema(o_r, o_r_ptr, o_media[0])
            _, n_schema, n_schema_ptr = _media_schema(n_r, n_r_ptr, n_media[0])
            if o_schema is not None and n_schema is not None:
                for f in self.schema(o_schema, o_schema_ptr, n_schema, n_schema_ptr, "response"):
                    out.append(_relocate(f, "response"))
        return out


def _github_removal(op: dict[str, Any]) -> Any:
    """GitHub marks deprecated endpoints with `x-github.removalDate` (seen in the 2026-03-10 spec)."""
    meta = op.get("x-github")
    return meta.get("removalDate") if isinstance(meta, dict) else None


def _pick_media(body: dict[str, Any], preferred: tuple[str, ...], prefer: str | None = None) -> tuple[str] | None:
    content = body.get("content")
    if not isinstance(content, dict) or not content:
        return None
    if prefer and prefer in content:
        return (prefer,)
    for media in preferred:
        if media in content:
            return (media,)
    for media in content:
        if "json" in media:
            return (media,)
    return None


def _media_schema(body: dict[str, Any], body_ptr: str, media: str) -> tuple[str, Any, str]:
    entry = body["content"].get(media)
    ptr = f"{body_ptr}/content/{_escape(media)}"
    if not isinstance(entry, dict) or "schema" not in entry:
        return media, None, ptr
    return media, entry["schema"], f"{ptr}/schema"


def _relocate(found: _Found, prefix: str) -> _Found:
    return _Found(
        found.rule,
        found.change_type,
        _join(prefix, found.field),
        found.what,
        found.quote,
        found.quote_side,
        found.pointer,
        found.effective_date,
    )


def _field_len(field_path: str | None) -> tuple[int, int]:
    return (field_path or "").count(".") + (field_path or "").count("[]"), len(field_path or "")


def _label(field_path: str) -> str:
    for head in ("request", "response"):
        if field_path == head:
            return f"{head} body"
        if field_path.startswith(head + "[]"):
            return f"{head} field `{field_path[len(head) :]}`"
    head, _, rest = field_path.partition(".")
    if head in ("request", "response"):
        return f"{head} field `{rest}`"
    if head in ("query", "header", "cookie"):
        return f"{head} parameter `{rest}`"
    return f"`{field_path}`" if field_path else "endpoint"


def _attach(found: _Found, method: str, path: str) -> SpecChange:
    summary = f"{method} {path}: {_label(found.field)} {found.what}"
    return SpecChange(
        found.rule,
        found.change_type,
        method,
        path,
        found.field or None,
        summary,
        found.quote,
        found.quote_side,
        found.pointer,
        found.effective_date,
    )


def diff_specs(old: Any, new: Any) -> list[SpecChange]:
    """All changes from `old` to `new`, both parsed OpenAPI documents (3.0 or 3.1)."""
    return _Differ(old, new).diff()
