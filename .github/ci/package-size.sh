#!/usr/bin/env bash
# Prints a Markdown table with the size of app packages and of the code in them.
#
#   package-size.sh <label>=<app.apk or bundle.aab> ...
#
# "Code" is the sum of the DEX files unpacked, the number Google Play names under "DEX code".
set -euo pipefail

echo "| Build | File | Code (DEX unpacked) | DEX files |"
echo "|---|---|---|---|"
for item in "$@"; do
  python3 -I - "${item%%=*}" "${item#*=}" <<'EOF'
import os, re, sys, zipfile
label, path = sys.argv[1:]
dex = [e.file_size for e in zipfile.ZipFile(path).infolist() if re.fullmatch(r"(?:.*/)?classes\d*\.dex", e.filename)]
print(f"| {label} | {os.path.getsize(path) / 1e6:.2f} MB | {sum(dex) / 1e6:.2f} MB | {len(dex)} |")
EOF
done
