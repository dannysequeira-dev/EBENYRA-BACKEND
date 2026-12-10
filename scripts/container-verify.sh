#!/bin/sh
# Runs inside the Compose `test` service. The source tree is mounted read-only, so build a copy.
set -eu
mkdir -p /tmp/work
cd /src
tar --exclude=./.git --exclude=./graphify-out --exclude='*/target' -cf - . | tar -xf - -C /tmp/work
cd /tmp/work
exec mvn --batch-mode --no-transfer-progress --strict-checksums "$@" verify
