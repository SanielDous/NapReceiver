#!/usr/bin/env bash
# Reports whether all four signing secrets are set. The workflow passes only "true" or "false"
# for each secret, never the secret itself.
set -euo pipefail

missing=()
[[ "${HAS_KEYSTORE:-false}" == true ]] || missing+=(RELEASE_KEYSTORE_BASE64)
[[ "${HAS_KEYSTORE_PASSWORD:-false}" == true ]] || missing+=(RELEASE_KEYSTORE_PASSWORD)
[[ "${HAS_KEY_ALIAS:-false}" == true ]] || missing+=(RELEASE_KEY_ALIAS)
[[ "${HAS_KEY_PASSWORD:-false}" == true ]] || missing+=(RELEASE_KEY_PASSWORD)

if (( ${#missing[@]} == 0 )); then
  echo "present=true" >> "$GITHUB_OUTPUT"
  echo "All signing secrets are set."
else
  echo "present=false" >> "$GITHUB_OUTPUT"
  echo "::notice title=Signing secrets missing::Not set: ${missing[*]}. Without them nothing is released and no tag is created. See docs/releasing.md."
fi
