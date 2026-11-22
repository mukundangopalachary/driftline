from datetime import date
from typing import Any

from driftline_collector.specdiff import SpecChange, diff_specs


def spec(paths: dict[str, Any], schemas: dict[str, Any] | None = None, version: str = "3.0.3") -> dict[str, Any]:
    return {"openapi": version, "info": {"title": "t"}, "paths": paths, "components": {"schemas": schemas or {}}}


def returns(schema: dict[str, Any], code: str = "200", **op: Any) -> dict[str, Any]:
    return {"responses": {code: {"description": "ok", "content": {"application/json": {"schema": schema}}}}, **op}


def takes(schema: dict[str, Any], media: str = "application/json", **op: Any) -> dict[str, Any]:
    return {"requestBody": {"content": {media: {"schema": schema}}}, "responses": {"204": {"description": "ok"}}, **op}


def obj(required: list[str] | None = None, **props: Any) -> dict[str, Any]:
    schema: dict[str, Any] = {"type": "object", "properties": props}
    if required:
        schema["required"] = required
    return schema


def summary(changes: list[SpecChange]) -> list[tuple[str, str]]:
    return sorted((c.change_type, c.summary) for c in changes)


STRING = {"type": "string"}


def test_identical_specs_have_no_changes() -> None:
    s = spec({"/a": {"get": returns(obj(id=STRING))}})
    assert diff_specs(s, s) == []


def test_wording_examples_and_extensions_are_noise() -> None:
    old = spec({"/a": {"get": returns(obj(id={"type": "string", "description": "The id."}), summary="Get A")}})
    new = spec(
        {
            "/a": {
                "get": returns(
                    obj(id={"type": "string", "description": "Unique id.", "example": "a_1", "x-oaiMeta": {"x": 1}}),
                    summary="Retrieve an A",
                    description="Longer words",
                )
            }
        }
    )
    assert diff_specs(old, new) == []


def test_enum_rewritten_as_const_is_noise() -> None:
    """OpenAI does this in bulk (commits titled 'Replace enum with const', seen 2026-11-20)."""
    old = spec({"/a": {"get": returns(obj(object={"type": "string", "enum": ["a"]}))}}, version="3.1.0")
    new = spec({"/a": {"get": returns(obj(object={"type": "string", "const": "a", "x-stainless-const": True}))}})
    assert diff_specs(old, new) == []


def test_the_ways_of_writing_nullable_are_equal() -> None:
    old = spec({"/a": {"get": returns(obj(v={"type": "string", "nullable": True}))}})
    for written in ({"type": ["string", "null"]}, {"anyOf": [{"type": "string"}, {"type": "null"}]}):
        assert diff_specs(old, spec({"/a": {"get": returns(obj(v=written))}}, version="3.1.0")) == []


def test_renamed_path_parameter_is_the_same_endpoint() -> None:
    old = spec({"/v1/customers/{id}": {"get": returns(obj(id=STRING))}})
    new = spec({"/v1/customers/{customer}": {"get": returns(obj(id=STRING))}})
    assert diff_specs(old, new) == []


def test_endpoints_removed_and_added() -> None:
    old = spec({"/a": {"get": returns(STRING, operationId="getA")}})
    new = spec({"/a": {"post": returns(STRING)}})
    changes = diff_specs(old, new)
    assert summary(changes) == [("additive", "POST /a: endpoint added"), ("breaking", "GET /a: endpoint removed")]
    [removed] = [c for c in changes if c.rule == "endpoint_removed"]
    assert removed.quote_side == "old" and removed.pointer == "/paths/~1a/get" and "getA" in removed.quote


def test_github_rate_removal_replays_as_a_breaking_response_change() -> None:
    """GitHub 2026-03-10: 'Remove deprecated rate property from rate limit endpoint', GET /rate_limit.
    Shapes trimmed from the real 2022-11-28 and 2026-03-10 specs."""
    schemas = {
        "rate-limit": obj(["limit"], limit={"type": "integer"}, remaining={"type": "integer"}),
        "rate-limit-overview": obj(
            ["rate", "resources"],
            resources=obj(core={"$ref": "#/components/schemas/rate-limit"}),
            rate={"$ref": "#/components/schemas/rate-limit"},
        ),
    }
    paths = {"/rate_limit": {"get": returns({"$ref": "#/components/schemas/rate-limit-overview"})}}
    old = spec(paths, schemas)
    new_schemas = dict(schemas)
    new_schemas["rate-limit-overview"] = obj(
        ["resources"], resources=obj(core={"$ref": "#/components/schemas/rate-limit"})
    )

    [change] = diff_specs(old, spec(paths, new_schemas))
    assert change.change_type == "breaking" and change.rule == "field_removed"
    assert (change.method, change.path, change.field) == ("GET", "/rate_limit", "response.rate")
    assert change.summary == "GET /rate_limit: response field `rate` removed"
    assert change.quote == '"rate": {"$ref": "#/components/schemas/rate-limit"}'
    assert (change.quote_side, change.pointer) == ("old", "/components/schemas/rate-limit-overview/properties/rate")


def test_request_field_changes() -> None:
    old = spec({"/teams": {"post": takes(obj(["name"], name=STRING, permission=STRING, privacy=STRING))}})
    new = spec(
        {
            "/teams": {
                "post": takes(obj(["name", "privacy", "org"], name=STRING, privacy=STRING, org=STRING, notes=STRING))
            }
        }
    )
    assert summary(diff_specs(old, new)) == [
        ("additive", "POST /teams: request field `notes` added"),
        ("breaking", "POST /teams: request field `org` added as required"),
        ("breaking", "POST /teams: request field `permission` removed"),
        ("breaking", "POST /teams: request field `privacy` is now required"),
    ]


def test_type_and_null_rules_depend_on_direction() -> None:
    old_schema = obj(n={"type": "integer"}, s={"type": "string", "nullable": True})
    new_schema = obj(n={"type": "string"}, s={"type": "string"})
    old = spec({"/a": {"get": returns(old_schema), "post": takes(old_schema)}})
    new = spec({"/a": {"get": returns(new_schema), "post": takes(new_schema)}})
    assert summary(diff_specs(old, new)) == [
        ("breaking", "GET /a: response field `n` can now be of type string"),
        ("breaking", "POST /a: request field `n` no longer accepts type integer"),
        ("breaking", "POST /a: request field `s` no longer accepts null"),
    ]
    # The other way round, only the response gaining null is breaking. Accepting more is not.
    assert ("breaking", "GET /a: response field `s` can now be null") in summary(diff_specs(new, old))


def test_enum_rules_depend_on_direction() -> None:
    old_schema = obj(status={"type": "string", "enum": ["active", "closed"]})
    new_schema = obj(status={"type": "string", "enum": ["active", "paused"]})
    old = spec({"/a": {"get": returns(old_schema), "post": takes(old_schema)}})
    new = spec({"/a": {"get": returns(new_schema), "post": takes(new_schema)}})
    assert summary(diff_specs(old, new)) == [
        ("additive", 'GET /a: response field `status` can return "paused"'),
        ("additive", 'POST /a: request field `status` accepts "paused"'),
        ("breaking", 'POST /a: request field `status` no longer accepts "closed"'),
    ]


def test_deprecations_carry_the_vendor_date() -> None:
    gh = {"category": "classroom", "deprecationDate": "2026-05-22", "removalDate": "2026-08-28"}
    old = spec({"/assignments/{id}": {"get": returns(obj(model={"type": "string", "enum": ["gpt-5"]}, a=STRING))}})
    new_op = returns(
        obj(
            model={
                "type": "string",
                "enum": ["gpt-5"],
                "x-openai-enum-deprecations": {"gpt-5": {"message": "Announced shutdown date: 2026-12-11. See docs."}},
            },
            a={"type": "string", "deprecated": True},
        ),
        deprecated=True,
    )
    new_op["x-github"] = gh
    changes = diff_specs(old, spec({"/assignments/{id}": {"get": new_op}}))
    by_field = {c.field: c for c in changes}
    assert {c.change_type for c in changes} == {"deprecation"}
    assert by_field[None].effective_date == date(2026, 8, 28)
    assert by_field[None].summary == "GET /assignments/{id}: endpoint endpoint deprecated, removal on 2026-08-28"
    assert by_field["response.model"].effective_date == date(2026, 12, 11)
    assert by_field["response.a"].effective_date is None


def test_parameters() -> None:
    old = spec(
        {
            "/a": {
                "parameters": [{"name": "X-Trace", "in": "header", "schema": STRING}],
                "get": {
                    "parameters": [
                        {"name": "page", "in": "query", "schema": {"type": "integer"}},
                        {"name": "sort", "in": "query", "schema": STRING},
                    ],
                    "responses": {"200": {"description": "ok"}},
                },
            }
        }
    )
    new = spec(
        {
            "/a": {
                "get": {
                    "parameters": [
                        {"name": "x-trace", "in": "header", "schema": STRING},
                        {"name": "sort", "in": "query", "required": True, "schema": STRING},
                        {"name": "cursor", "in": "query", "schema": STRING},
                        {"name": "org", "in": "query", "required": True, "schema": STRING},
                    ],
                    "responses": {"200": {"description": "ok"}},
                }
            }
        }
    )
    assert summary(diff_specs(old, new)) == [
        ("additive", "GET /a: query parameter `cursor` added"),
        ("breaking", "GET /a: query parameter `org` added as required"),
        ("breaking", "GET /a: query parameter `page` removed"),
        ("breaking", "GET /a: query parameter `sort` is now required"),
    ]


def test_a_schema_that_contains_itself_does_not_loop() -> None:
    node = obj(id=STRING, children={"type": "array", "items": {"$ref": "#/components/schemas/node"}})
    new_node = obj(id=STRING, name=STRING, children={"type": "array", "items": {"$ref": "#/components/schemas/node"}})
    paths = {"/tree": {"get": returns({"$ref": "#/components/schemas/node"})}}
    assert summary(diff_specs(spec(paths, {"node": node}), spec(paths, {"node": new_node}))) == [
        ("additive", "GET /tree: response field `name` added")
    ]


def test_a_shared_schema_reached_twice_is_reported_once_at_its_shortest_path() -> None:
    """Stripe nests expandable objects inside each other. One edit must not become thousands of rows."""
    customer = obj(id=STRING)
    charge = obj(customer={"anyOf": [STRING, {"$ref": "#/components/schemas/customer"}]})
    invoice = obj(customer={"$ref": "#/components/schemas/customer"}, charge={"$ref": "#/components/schemas/charge"})
    paths = {"/invoices": {"get": returns({"$ref": "#/components/schemas/invoice"})}}
    old = spec(paths, {"customer": customer, "charge": charge, "invoice": invoice})
    new = spec(paths, {"customer": obj(id=STRING, email=STRING), "charge": charge, "invoice": invoice})
    assert summary(diff_specs(old, new)) == [("additive", "GET /invoices: response field `customer.email` added")]


def test_form_encoded_request_bodies_are_compared() -> None:
    """Stripe's request bodies are application/x-www-form-urlencoded."""
    media = "application/x-www-form-urlencoded"
    old = spec({"/v1/charges": {"post": takes(obj(amount={"type": "integer"}, source=STRING), media)}})
    new = spec({"/v1/charges": {"post": takes(obj(amount={"type": "integer"}), media)}})
    assert summary(diff_specs(old, new)) == [("breaking", "POST /v1/charges: request field `source` removed")]


def test_success_status_replaced() -> None:
    old = spec({"/a": {"post": returns(STRING, code="200")}})
    new = spec({"/a": {"post": returns(STRING, code="201")}})
    assert summary(diff_specs(old, new)) == [
        ("breaking", "POST /a: response body success status changed from 200 to 201")
    ]


def test_union_shapes() -> None:
    old_schema = {"oneOf": [{"$ref": "#/components/schemas/text"}, {"$ref": "#/components/schemas/image"}]}
    new_schema = {"oneOf": [{"$ref": "#/components/schemas/text"}, {"$ref": "#/components/schemas/audio"}]}
    schemas = {"text": obj(text=STRING), "image": obj(url=STRING), "audio": obj(data=STRING)}
    old = spec({"/a": {"get": returns(old_schema), "post": takes(old_schema)}}, schemas)
    new = spec({"/a": {"get": returns(new_schema), "post": takes(new_schema)}}, schemas)
    assert summary(diff_specs(old, new)) == [
        ("additive", "GET /a: response body can return a new ref:audio shape"),
        ("additive", "POST /a: request body accepts a new ref:audio shape"),
        ("breaking", "POST /a: request body no longer accepts the ref:image shape"),
    ]
