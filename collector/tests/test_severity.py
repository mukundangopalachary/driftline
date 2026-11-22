from datetime import date

import pytest

from driftline_collector.severity import severity

TODAY = date(2026, 11, 22)


@pytest.mark.parametrize(
    ("change_type", "effective", "expected"),
    [
        ("breaking", None, "high"),
        ("breaking", date(2027, 1, 15), "medium"),
        ("breaking", date(2026, 11, 29), "high"),  # 7 days away
        ("breaking", date(2026, 8, 28), "high"),  # already past
        ("deprecation", None, "medium"),
        ("deprecation", date(2026, 12, 11), "medium"),
        ("deprecation", date(2026, 11, 25), "high"),
        ("additive", None, "low"),
        ("docs_only", None, "low"),
        ("additive", date(2026, 11, 23), "high"),
    ],
)
def test_severity_table(change_type: str, effective: date | None, expected: str) -> None:
    assert severity(change_type, effective, TODAY) == expected
