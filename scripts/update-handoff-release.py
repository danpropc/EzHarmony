#!/usr/bin/env python3
"""Updates handoff.md header and release history table after a new EzHarmony release."""
import re
import sys
from pathlib import Path


def main() -> None:
    if len(sys.argv) < 5:
        print("Usage: update-handoff-release.py <date> <release_tag> <upstream_tag> <short_sha> [summary]")
        sys.exit(1)

    today, rel_tag, up_tag, sha = sys.argv[1:5]
    summary = (
        sys.argv[5]
        if len(sys.argv) > 5
        else f"Tự động đồng bộ từ bản phát hành upstream `{up_tag}` kèm thương hiệu EzHarmony & bản port iOS."
    )

    handoff = Path("handoff.md")
    text = handoff.read_text(encoding="utf-8")

    text = re.sub(
        r"> \*\*Cập nhật lần cuối:\*\* `[^`]+`",
        f"> **Cập nhật lần cuối:** `{today}`",
        text,
        count=1,
    )
    text = re.sub(
        r"> \*\*Bản phát hành mới nhất:\*\* .*",
        f"> **Bản phát hành mới nhất:** [`{rel_tag}`](https://github.com/danpropc/SimpMusicPort/releases/tag/{rel_tag}) (nhánh `dev`, commit `{sha}`, đồng bộ từ upstream `{up_tag}`)",
        text,
        count=1,
    )

    row = (
        f"| **[`{rel_tag}`](https://github.com/danpropc/SimpMusicPort/releases/tag/{rel_tag})** "
        f"| `{sha}` | Auto-sync CI | {summary} |\n"
    )
    marker = "| :--- | :--- | :--- | :--- |\n"
    if marker in text and f"[`{rel_tag}`]" not in text:
        text = text.replace(marker, marker + row, 1)

    handoff.write_text(text, encoding="utf-8")
    print(f"Updated handoff.md for {rel_tag} ({sha})")


if __name__ == "__main__":
    main()
