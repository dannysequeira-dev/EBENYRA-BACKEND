#!/bin/sh
# Runs the hook regression suite on Linux (BusyBox ash, Alpine, a newer Git than the Windows one), in a container
# with the repository mounted read-only and no network. A container is Linux evidence, not a Linux host.
# Usage: sh tests/hooks/run-linux.sh
set -eu
cd "$(dirname "$0")/../.."
IMAGE=alpine/git@sha256:e4b3f90659bd0bb4f68a3ebbefe976ec5d7b65e9299ec7f11448ecb876b719ec # alpine/git, Git 2.56.1
here=$(pwd -W 2>/dev/null || pwd)
MSYS_NO_PATHCONV=1 exec docker run --rm --network none --entrypoint sh -v "$here:/repo:ro" "$IMAGE" /repo/tests/hooks/run.sh
