#!/bin/sh
# Hadolint every Dockerfile with a digest-pinned linter.
set -eu
cd "$(git rev-parse --show-toplevel)"
image=hadolint/hadolint@sha256:27086352fd5e1907ea2b934eb1023f217c5ae087992eb59fde121dce9c9ff21e
files=$(git ls-files --cached --others --exclude-standard | grep -E '(^|/)Dockerfile(\.[A-Za-z0-9_-]+)?$' || :)
if [ -z "$files" ]; then echo "No Dockerfiles to lint."; exit 0; fi
for f in $files; do
  echo "hadolint $f"
  docker run --rm -i --network none "$image" hadolint --failure-threshold warning - < "$f"
done
