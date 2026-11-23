from driftline_collector.changelog import new_entries, split_entries

# Shape copied from GitHub's descriptions/api.github.com/CHANGELOG.md (2026-11-22), shortened.
CHANGELOG = """# REST API Breaking Changes for GitHub Free, Pro & Team

For more information about GitHub REST API versioning, see "[API Versions](https://docs.github.com/rest)".

## Version 2026-03-10

- **Remove deprecated `rate` property from rate limit endpoint**
  The `rate` property has been deprecated since 2021 and duplicates information
  available in the `resources.core` property.

  <details>
  <summary><strong>Affected endpoints</strong></summary>

  - `GET /rate_limit`

  </details>

- **Remove deprecated `permission` property from request when a team is created**

  - `POST /orgs/{org}/teams`

## Version 2022-11-28

The first version.
"""


def test_entries_are_top_level_items_under_their_heading() -> None:
    """A section without list items (like the intro) is one entry."""
    entries = split_entries(CHANGELOG)
    assert [(e.heading, e.text.splitlines()[0]) for e in entries] == [
        (
            "REST API Breaking Changes for GitHub Free, Pro & Team",
            "For more information about GitHub REST API "
            'versioning, see "[API Versions](https://docs.github.com/rest)".',
        ),
        ("Version 2026-03-10", "- **Remove deprecated `rate` property from rate limit endpoint**"),
        ("Version 2026-03-10", "- **Remove deprecated `permission` property from request when a team is created**"),
        ("Version 2022-11-28", "The first version."),
    ]
    # Nested list items and the details block stay inside their entry.
    assert "`GET /rate_limit`" in entries[1].text and "</details>" in entries[1].text


def test_only_new_entries_are_returned() -> None:
    added = CHANGELOG.replace(
        "## Version 2026-03-10\n\n",
        "## Version 2026-03-10\n\n- **Remove deprecated `hub_url` property from API root response**\n\n",
    )
    assert [e.text for e in new_entries(CHANGELOG, added)] == [
        "- **Remove deprecated `hub_url` property from API root response**"
    ]


def test_rewrapped_or_moved_entries_are_not_new() -> None:
    rewrapped = CHANGELOG.replace("duplicates information\n  available", "duplicates information available")
    assert new_entries(CHANGELOG, rewrapped) == []


# Shape copied from Google's Gemini deprecations page (aistudio.google.com/docs/deprecations.md, 2026-11-23).
DEPRECATIONS = """# Gemini deprecations

## Gemini 2.0 models  {% id="gemini-2.0-models" %}

### Deprecated models  {% id="gemini-2.0-deprecated-models" %}

{% table %}
  * Model
  * Shutdown date
  * Recommended replacement

  ---

  * `gemini-2.0-flash`
  * June 1, 2026
  * `gemini-3.6-flash`

  ---

  * `gemini-2.0-flash-lite`
  * June 1, 2026
  * `gemini-3.6-flash-lite`
{% /table %}
"""


def test_markdoc_table_rows_are_entries_and_tags_leave_headings() -> None:
    rows = [e for e in split_entries(DEPRECATIONS) if "(columns:" in e.heading]
    assert [e.heading for e in rows] == [
        "Deprecated models (columns: Model, Shutdown date, Recommended replacement)"
    ] * 2
    assert rows[0].text == "* `gemini-2.0-flash`\n  * June 1, 2026\n  * `gemini-3.6-flash`"


def test_a_new_table_row_is_the_only_new_entry() -> None:
    added = DEPRECATIONS.replace(
        "{% /table %}",
        "\n  ---\n\n  * `gemini-2.5-flash`\n  * March 1, 2027\n  * `gemini-3.6-flash`\n{% /table %}",
    )
    assert [e.text.splitlines()[0] for e in new_entries(DEPRECATIONS, added)] == ["* `gemini-2.5-flash`"]
