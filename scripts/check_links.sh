#!/usr/bin/env bash
set -euo pipefail

# Verify that active docs, templates, workflows, metadata, and app/build config
# do not reference archived upstream repository or dead documentation URLs.
# Historical release notes under changelogs/ are intentionally excluded.

PATTERN='AndroidIDEOfficial[/]AndroidIDE([^[:alnum:]_-]|$)|docs[.]androidide[.]com|m[.]androidide[.]com'

matches="$(git grep -niE "$PATTERN" -- ':!changelogs/*' || true)"
if [ -n "$matches" ]; then
  echo "::error::Forbidden upstream URLs found in active repository files:"
  echo "$matches"
  exit 1
fi

echo "Link-hygiene check passed: no forbidden upstream URLs found."
