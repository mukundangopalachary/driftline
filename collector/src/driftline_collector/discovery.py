"""Convert a Google Discovery document into the OpenAPI shape the spec diff reads (decisions/0029).

Google publishes the Gemini API as a Discovery document, not OpenAPI (research/gemini.md). The diff only needs
paths, methods, parameters, request and response schemas and deprecation markers, so this maps exactly those:

| Discovery | OpenAPI shape |
|---|---|
| method `httpMethod` + `flatPath` (`v1beta/models/{modelsId}:generateContent`) | `paths["/" + flatPath][verb]` |
| `parameters` with `location: query` | query parameters (path parameters are matched by position anyway) |
| `request` / `response` `{"$ref": "Name"}` | request body / 200 response with `#/components/schemas/Name` |
| `schemas` (`type`, `properties`, `items`, `additionalProperties`, `enum`, `$ref`) | `components.schemas` |
| `deprecated: true` on methods, parameters, schemas | `deprecated: true` |
| `enumDeprecated` (one flag per enum value) | `x-driftline-enum-deprecated` (the deprecated values) |

Descriptions are dropped: the diff never compares them (noise rules in specdiff.py).
"""

from typing import Any

METHODS = {"GET", "PUT", "POST", "DELETE", "PATCH", "HEAD", "OPTIONS"}


def is_discovery(document: Any) -> bool:
    return isinstance(document, dict) and "discoveryVersion" in document and "resources" in document


def _schema(node: Any) -> Any:
    if not isinstance(node, dict):
        return node
    if "$ref" in node and isinstance(node["$ref"], str):
        out: dict[str, Any] = {"$ref": "#/components/schemas/" + node["$ref"]}
        if node.get("deprecated") is True:
            out["deprecated"] = True
        return out
    out = {}
    for key in ("type", "format", "deprecated", "readOnly"):
        if key in node:
            out[key] = node[key]
    if isinstance(node.get("enum"), list):
        out["enum"] = list(node["enum"])
        flags = node.get("enumDeprecated")
        if isinstance(flags, list):
            deprecated = [v for v, flag in zip(node["enum"], flags, strict=False) if flag is True]
            if deprecated:
                out["x-driftline-enum-deprecated"] = deprecated
    if isinstance(node.get("properties"), dict):
        out["properties"] = {name: _schema(sub) for name, sub in node["properties"].items()}
    if isinstance(node.get("items"), dict):
        out["items"] = _schema(node["items"])
    if isinstance(node.get("additionalProperties"), dict):
        out["additionalProperties"] = _schema(node["additionalProperties"])
    return out


def _operation(method: dict[str, Any]) -> dict[str, Any]:
    op: dict[str, Any] = {}
    if isinstance(method.get("id"), str):
        op["operationId"] = method["id"]
    if method.get("deprecated") is True:
        op["deprecated"] = True
    params = []
    for name, param in (method.get("parameters") or {}).items():
        if not isinstance(param, dict) or param.get("location") != "query":
            continue
        entry: dict[str, Any] = {"name": name, "in": "query", "schema": _schema(param)}
        if param.get("required") is True:
            entry["required"] = True
        if param.get("deprecated") is True:
            entry["deprecated"] = True
        params.append(entry)
    if params:
        op["parameters"] = params
    if isinstance(method.get("request"), dict):
        op["requestBody"] = {"content": {"application/json": {"schema": _schema(method["request"])}}}
    response: dict[str, Any] = {"description": ""}
    if isinstance(method.get("response"), dict):
        response["content"] = {"application/json": {"schema": _schema(method["response"])}}
    op["responses"] = {"200": response}
    return op


def to_openapi(document: dict[str, Any]) -> dict[str, Any]:
    paths: dict[str, dict[str, Any]] = {}

    def walk(resources: Any) -> None:
        if not isinstance(resources, dict):
            return
        for resource in resources.values():
            if not isinstance(resource, dict):
                continue
            for method in (resource.get("methods") or {}).values():
                if not isinstance(method, dict):
                    continue
                verb = str(method.get("httpMethod", "")).upper()
                path = method.get("flatPath") or method.get("path")
                if verb in METHODS and isinstance(path, str):
                    paths.setdefault("/" + path.lstrip("/"), {})[verb.lower()] = _operation(method)
            walk(resource.get("resources"))

    walk(document.get("resources"))
    schemas = {name: _schema(schema) for name, schema in (document.get("schemas") or {}).items()}
    return {
        "openapi": "3.0.0",
        "info": {"title": document.get("title", ""), "version": document.get("version", "")},
        "paths": paths,
        "components": {"schemas": schemas},
    }
