#!/bin/sh
# Hadolint every Dockerfile with a digest-pinned linter.
set -eu
top=$(git rev-parse --show-toplevel) || { echo "Not inside a git work tree." >&2; exit 1; }
cd "$top" || { echo "Cannot enter $top." >&2; exit 1; }
image=hadolint/hadolint@sha256:27086352fd5e1907ea2b934eb1023f217c5ae087992eb59fde121dce9c9ff21e
listed=$(git ls-files --cached --others --exclude-standard) || { echo "git ls-files failed; the Dockerfiles cannot be listed." >&2; exit 1; }
files=$(printf '%s\n' "$listed" | grep -E '(^|/)Dockerfile(\.[A-Za-z0-9_-]+)?$' || :)
if [ -z "$files" ]; then echo "No Dockerfiles to lint."; exit 0; fi
for f in $files; do
  echo "hadolint $f"
  docker run --rm -i --network none "$image" hadolint --failure-threshold warning - < "$f"
done
