"""Severity from change type and the vendor's date. Set by code, never by the LLM (docs/design/collector-schema.md).

| Change | Severity |
|---|---|
| Any change whose vendor date is 7 days away or less (or already past) | high |
| Breaking, already live or no date | high |
| Breaking, vendor date in the future | medium |
| Deprecation | medium |
| Additive, docs only | low |

The stored value is the severity at detection time. Stage 3 works out current urgency from it and the date.
"""

from datetime import date, timedelta
from typing import Literal

Severity = Literal["high", "medium", "low"]

SOON = timedelta(days=7)


def severity(change_type: str, effective_date: date | None, today: date) -> Severity:
    if effective_date is not None and effective_date - today <= SOON:
        return "high"
    if change_type == "breaking":
        return "medium" if effective_date is not None else "high"
    if change_type == "deprecation":
        return "medium"
    return "low"
