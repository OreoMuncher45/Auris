#!/bin/sh
# Builds and runs the loop mix renderer's host tests.
set -e
here="$(cd "$(dirname "$0")" && pwd)"
native="$here/../.."
out="$(mktemp -d)"
trap 'rm -rf "$out"' EXIT
"${CXX:-c++}" -std=c++17 -O1 -I"$native" -I"$native/third_party" \
  "$here/span_gains_test.cpp" "$native/loopmix/loop_mix_renderer.cpp" -o "$out/span_gains_test"
"$out/span_gains_test"
