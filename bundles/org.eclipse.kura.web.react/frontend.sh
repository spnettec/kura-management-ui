#!/bin/sh
# SPDX-License-Identifier: EPL-2.0
# Maven invokes this once in prepare-package. A pinned ZIP needs no Node runtime.
set -eu
module=$(cd "$(dirname "$0")" && pwd)
output=$1
case "${KURA_EMBEDDED_ZIP:-}" in
    "")
        if [ -n "${KURA_EMBEDDED_SHA256:-}" ]; then
            echo "KURA_EMBEDDED_SHA256 requires KURA_EMBEDDED_ZIP" >&2
            exit 2
        fi
        console=${KURA_CONSOLE_FRONTEND:-"$module/../../../kura-management-console/frontend/react"}
        if [ "$output" = --check ]; then
            for tool in node npm; do
                command -v "$tool" >/dev/null || { echo "Missing $tool for the embedded console" >&2; exit 2; }
            done
            for file in package.json package-lock.json embedded/build.py embedded/index.html; do
                [ -r "$console/$file" ] || { echo "Missing embedded console source: $console/$file" >&2; exit 2; }
            done
            exit 0
        fi
        (
            cd "$console"
            if ! test -x node_modules/.bin/vite; then npm ci; fi
            npm run build:embedded -- --out "$module/target/archive"
        )
        set -- "$module"/target/archive/yofc-console-*.zip
        [ "$#" = 1 ] && [ -f "$1" ] || { echo "Expected one React archive" >&2; exit 2; }
        KURA_EMBEDDED_ZIP=$1
        KURA_EMBEDDED_SHA256=$(cut -d ' ' -f1 "$1.sha256")
        ;;
    /*) : "${KURA_EMBEDDED_SHA256:?Specify the trusted SHA-256 digest of KURA_EMBEDDED_ZIP}" ;;
    *) echo "KURA_EMBEDDED_ZIP must be an absolute path." >&2; exit 2 ;;
esac
exec python3 "$module/unpack.py" "$KURA_EMBEDDED_ZIP" "$KURA_EMBEDDED_SHA256" "$output"
