#!/bin/sh
set -eu
cd "$(git rev-parse --show-toplevel)"
if [ -d .github/workflows ] && find .github/workflows -type f -print | grep -q .; then echo "GitHub Actions are prohibited." >&2; exit 1; fi
command -v docker >/dev/null 2>&1 || { echo "Docker is required." >&2; exit 1; }
docker compose config --quiet
services=$(docker compose config --services)
has_service() { printf '%s\n' "$services" | grep -qx "$1"; }
has_service lint || { echo "Compose lint service missing." >&2; exit 1; }
docker compose run --rm lint
has_service secrets || { echo "Compose secrets service missing." >&2; exit 1; }
docker compose run --rm secrets
sh scripts/check-dockerfiles.sh
# Every shell script must at least parse: the recovery scripts are run rarely and under stress.
for script in $(git ls-files --cached --others --exclude-standard '*.sh'); do
  sh -n "$script" || { echo "Shell syntax error in $script" >&2; exit 1; }
done
if has_service test; then
  trap 'docker compose down --remove-orphans >/dev/null 2>&1 || :' EXIT
  # A fresh database per run: stale schemas must never make a test pass.
  docker compose rm --stop --force --volumes test-db test-control-db >/dev/null 2>&1 || :
  docker compose run --rm test
elif git ls-files | grep -Eq '(^|/)(pom\.xml|build\.gradle(\.kts)?|go\.mod|Cargo\.toml|[^/]+\.csproj|package\.json)$|\.(java|go|rs|cs)$'; then
  echo "Application files detected but Compose test service missing." >&2
  exit 1
else
  echo "Documentation-only phase: no application tests exist."
fi
echo "Available local quality gates passed."
