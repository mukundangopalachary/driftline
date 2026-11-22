#!/usr/bin/env bash
# Build the native tree-sitter libraries the scan service loads (decisions/0027): the core and the TypeScript
# grammars, from pinned source releases. Output: scan/native/ (git-ignored). The scan Dockerfile does the same in a
# build stage. Needs curl, tar, cc and make. Safe to run again.
set -euo pipefail

TREE_SITTER_VERSION="0.27.2"
TS_GRAMMAR_VERSION="0.23.2"

cd "$(dirname "$0")/.."
OUT="${1:-scan/native}"
mkdir -p "$OUT"
OUT="$(cd "$OUT" && pwd)"
work="$(mktemp -d)"
trap 'rm -rf "$work"' EXIT

curl -fsSL "https://github.com/tree-sitter/tree-sitter/archive/refs/tags/v${TREE_SITTER_VERSION}.tar.gz" | tar -xz -C "$work"
curl -fsSL "https://github.com/tree-sitter/tree-sitter-typescript/archive/refs/tags/v${TS_GRAMMAR_VERSION}.tar.gz" | tar -xz -C "$work"

core="$work/tree-sitter-${TREE_SITTER_VERSION}"
cc -O2 -fPIC -shared -std=c11 -D_POSIX_C_SOURCE=200112L -D_DEFAULT_SOURCE -I "$core/lib/include" -I "$core/lib/src" "$core/lib/src/lib.c" -o "$OUT/libtree-sitter.so"

grammars="$work/tree-sitter-typescript-${TS_GRAMMAR_VERSION}"
for dialect in typescript tsx; do
  src="$grammars/$dialect/src"
  cc -O2 -fPIC -shared -I "$src" "$src/parser.c" "$src/scanner.c" -o "$OUT/libtree-sitter-${dialect}.so"
done

echo "Built in $OUT:"
ls -1 "$OUT"
