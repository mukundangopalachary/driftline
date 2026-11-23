import copy
from typing import Any

from driftline_collector.discovery import is_discovery, to_openapi
from driftline_collector.specdiff import diff_specs

# Shape copied from the real v1beta Discovery document (2026-11-23), cut down.
DOC: dict[str, Any] = {
    "kind": "discovery#restDescription",
    "discoveryVersion": "v1",
    "revision": "20261122",
    "resources": {
        "models": {
            "methods": {
                "generateContent": {
                    "id": "generativelanguage.models.generateContent",
                    "httpMethod": "POST",
                    "path": "v1beta/{+model}:generateContent",
                    "flatPath": "v1beta/models/{modelsId}:generateContent",
                    "parameters": {"model": {"location": "path", "required": True, "type": "string"}},
                    "request": {"$ref": "GenerateContentRequest"},
                    "response": {"$ref": "GenerateContentResponse"},
                },
                "list": {
                    "httpMethod": "GET",
                    "flatPath": "v1beta/models",
                    "parameters": {"pageSize": {"location": "query", "type": "integer"}},
                    "response": {"$ref": "ListModelsResponse"},
                },
            }
        }
    },
    "schemas": {
        "GenerateContentRequest": {
            "type": "object",
            "properties": {
                "contents": {"type": "array", "items": {"$ref": "Content"}},
                "safetyLevel": {
                    "type": "string",
                    "enum": ["LOW", "HIGH", "LEGACY"],
                    "enumDeprecated": [False, False, False],
                },
            },
        },
        "GenerateContentResponse": {"type": "object", "properties": {"responseId": {"type": "string"}}},
        "ListModelsResponse": {
            "type": "object",
            "properties": {"models": {"type": "array", "items": {"type": "string"}}},
        },
        "Content": {"type": "object", "properties": {"role": {"type": "string"}}},
    },
}


def summaries(old: dict[str, Any], new: dict[str, Any]) -> list[tuple[str, str]]:
    return sorted((c.change_type, c.summary) for c in diff_specs(to_openapi(old), to_openapi(new)))


def test_methods_become_paths_with_schema_refs() -> None:
    spec = to_openapi(DOC)
    op = spec["paths"]["/v1beta/models/{modelsId}:generateContent"]["post"]
    assert op["requestBody"]["content"]["application/json"]["schema"] == {
        "$ref": "#/components/schemas/GenerateContentRequest"
    }
    assert spec["paths"]["/v1beta/models"]["get"]["parameters"] == [
        {"name": "pageSize", "in": "query", "schema": {"type": "integer"}}
    ]
    assert is_discovery(DOC) and not is_discovery(spec)


def test_the_daily_revision_alone_is_not_a_change() -> None:
    new = copy.deepcopy(DOC)
    new["revision"] = "20261123"
    assert summaries(DOC, new) == []


def test_removed_fields_deprecated_methods_and_deprecated_enum_values() -> None:
    new = copy.deepcopy(DOC)
    del new["schemas"]["GenerateContentResponse"]["properties"]["responseId"]
    new["resources"]["models"]["methods"]["list"]["deprecated"] = True
    new["schemas"]["GenerateContentRequest"]["properties"]["safetyLevel"]["enumDeprecated"] = [False, False, True]
    assert summaries(DOC, new) == [
        ("breaking", "POST /v1beta/models/{modelsId}:generateContent: response field `responseId` removed"),
        ("deprecation", "GET /v1beta/models: endpoint deprecated"),
        (
            "deprecation",
            'POST /v1beta/models/{modelsId}:generateContent: request field `safetyLevel` value "LEGACY" deprecated: '
            "deprecated",
        ),
    ]
