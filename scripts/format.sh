#!/bin/sh
# Applies the pinned formatter in a container, writing back to the working tree.
set -eu
cd "$(git rev-parse --show-toplevel)"
MSYS_NO_PATHCONV=1 docker compose run --rm --no-deps -v "$(pwd -W 2>/dev/null || pwd):/rw" -w /rw test mvn --batch-mode --no-transfer-progress -q spotless:apply
