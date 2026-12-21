#!/usr/bin/env bash
# Diagnostic: open a downloaded Oracle Forms .jnlp so OpenWebStart runs the applet on Java 8.
# The Forms JNLP asks for "1.8+", which OpenWebStart satisfies with its own bundled Java 11, so it never
# switches to Java 8. This copies the JNLP, requires Java 1.8.*, drops the JavaFX requirement, and opens it.
# Usage: scripts/forms/open-jnlp-java8.sh [path/to/file.jnlp]   (default: newest .jnlp in ~/Downloads)
# The JNLP contains a one-time login ticket: download a fresh one right before running this.
set -euo pipefail

SRC="${1:-$(ls -t "$HOME"/Downloads/*.jnlp 2>/dev/null | head -1 || true)}"
[[ -n "$SRC" && -f "$SRC" ]] || { echo "No .jnlp found. Pass a path or save one to ~/Downloads." >&2; exit 1; }

OUT_DIR="$(mktemp -d "${TMPDIR:-/tmp}/forms-jnlp.XXXXXX")"
OUT="$OUT_DIR/forms-java8.jnlp"

sed -E \
  -e 's#(<j2se[^>]*version=")1\.8\+"#\11.8*"#' \
  -e '/<jfx:javafx-runtime/d' \
  "$SRC" > "$OUT"

grep -q 'version="1.8\*"' "$OUT" || { echo "Could not find <j2se version=\"1.8+\"> in $SRC; not patched." >&2; exit 1; }
echo "Patched copy: $OUT"
open -a "OpenWebStart javaws" "$OUT"
echo "Launched. Check the newest ~/.config/icedtea-web/log/*: it should mention Java 1.8 / a stage2 log."
