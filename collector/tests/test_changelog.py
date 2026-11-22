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
