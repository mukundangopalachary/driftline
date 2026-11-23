"""Split a Markdown changelog into entries, and find the entries that are new since the previous version.

An entry is a top-level list item (`- ` or `* ` at the start of a line) with its indented continuation lines,
under the nearest heading. A section with a heading but no list items is one entry. This fits GitHub's
`CHANGELOG.md` (`## Version 2026-03-10`, then `- **Title**` items) and most hand-written changelogs.

Markdoc tables (`{% table %}` ... `{% /table %}`, rows of bullet cells separated by `---`), as on Google's Gemini
deprecations page, give **one entry per row**, so adding a model row does not make the whole section new. The row
text stays as written (quotes are checked against it); the column names go into the heading for context.
Markdoc tags in headings (`{% id="..." %}`) are dropped.
"""

import hashlib
import re
from dataclasses import dataclass

_HEADING = re.compile(r"^(#{1,6})\s+(.*\S)\s*$")
_MARKDOC_TAG = re.compile(r"\s*\{%.*?%\}")
_TABLE_START = re.compile(r"^\s*\{%\s*table\b.*%\}\s*$")
_TABLE_END = re.compile(r"^\s*\{%\s*/table\s*%\}\s*$")
_ROW_RULE = re.compile(r"^\s*---+\s*$")
_ITEM = re.compile(r"^[-*]\s+")


@dataclass(frozen=True)
class Entry:
    heading: str  # the nearest heading above, e.g. "Version 2026-03-10"
    text: str  # the entry exactly as written in the file, so a quote from it is also in the snapshot

    @property
    def key(self) -> str:
        """Stable identity: heading plus text with whitespace collapsed (re-wrapping a line is not a new entry)."""
        return hashlib.sha256(f"{self.heading}\x1f{normalise(self.text)}".encode()).hexdigest()


def normalise(text: str) -> str:
    return " ".join(text.split())


def split_entries(markdown: str) -> list[Entry]:
    entries: list[Entry] = []
    heading = ""
    section: list[str] = []  # lines of a section that has no list items (yet)
    item: list[str] | None = None
    section_has_items = False

    def close_item() -> None:
        nonlocal item
        if item is not None:
            text = "\n".join(item).strip()
            if text:
                entries.append(Entry(heading, text))
            item = None

    def close_section() -> None:
        nonlocal section
        text = "\n".join(section).strip()
        if heading and text and not section_has_items:
            entries.append(Entry(heading, text))
        section = []

    lines = markdown.splitlines()
    i = 0
    while i < len(lines):
        line = lines[i]
        i += 1
        match = _HEADING.match(line)
        if match:
            close_item()
            close_section()
            heading, section_has_items = _MARKDOC_TAG.sub("", match.group(2)).strip(), False
            continue
        if _TABLE_START.match(line):
            close_item()
            rows: list[list[str]] = [[]]
            while i < len(lines) and not _TABLE_END.match(lines[i]):
                if _ROW_RULE.match(lines[i]):
                    rows.append([])
                elif lines[i].strip():
                    rows[-1].append(lines[i])
                i += 1
            i += 1  # the closing tag
            rows = [r for r in rows if r]
            if len(rows) > 1:
                columns = ", ".join(c.strip().lstrip("*- ").strip() for c in rows[0])
                for row in rows[1:]:
                    entries.append(Entry(f"{heading} (columns: {columns})", "\n".join(row).strip()))
                section_has_items = True
            continue
        if _ITEM.match(line):
            close_item()
            item, section_has_items = [line], True
        elif item is not None and (line.startswith((" ", "\t")) or not line.strip()):
            item.append(line)
        else:
            close_item()
            section.append(line)
    close_item()
    close_section()
    return entries


def new_entries(old: str, new: str) -> list[Entry]:
    """Entries in `new` that were not in `old`, in file order. Moved or re-wrapped entries are not new."""
    seen = {entry.key for entry in split_entries(old)}
    result, added = [], set()
    for entry in split_entries(new):
        if entry.key not in seen and entry.key not in added:
            result.append(entry)
            added.add(entry.key)
    return result
