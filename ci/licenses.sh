#!/usr/bin/env bash
# License gate: every runtime dependency of the Android, desktop and Web builds (MASTER_SPEC section 11), and the
# native PDFium libraries with their bundled components (tools/pdfium/licenses.txt).
source "$(dirname "$0")/lib.sh"
bash tools/pdfium/fetch.sh
if ! run_gradle licenses checkLicenses --no-configuration-cache; then
    grep -E '^checkLicenses:|^  .*: (FORBIDDEN|LGPL|unknown license|no license|not unpacked)' "$LOG_DIR/licenses.log" || true
    exit 1
fi
grep -E '^checkLicenses:|^  native components:' "$LOG_DIR/licenses.log" || true
