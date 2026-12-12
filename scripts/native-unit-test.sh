#!/usr/bin/env bash
# Builds and runs the native unit tests (pure C++ with no Android dependencies) with the build
# machine's C++ compiler.
set -euo pipefail

root="$(cd "$(dirname "$0")/.." && pwd)"
compiler="${CXX:-c++}"
out="$(mktemp -d "${TMPDIR:-/tmp}/linkdesk-native-test.XXXXXX")"
trap 'rm -rf "$out"' EXIT

"$compiler" -std=c++17 -Wall -Wextra -Werror -O1 -fsanitize=address,undefined \
    -I "$root/app/src/main/cpp" \
    "$root/app/src/test/cpp/tile_diff_test.cpp" -o "$out/tile_diff_test"
"$out/tile_diff_test"
