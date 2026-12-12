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
# The checked-publication workflow (pre-push evidence, push-checked) is itself part of the gate.
sh tests/hooks/run.sh
# A hook that is not executable in the index is silently ignored by Git on Linux and macOS, and a hook is not covered by the "*.sh" syntax check above.
for hook in .githooks/*; do
  sh -n "$hook" || { echo "Shell syntax error in $hook" >&2; exit 1; }
  case "$(git ls-files -s -- "$hook")" in "100755 "*) ;; *) echo "$hook must be committed with mode 100755." >&2; exit 1 ;; esac
done
# A gate that was killed (for example by the host running out of memory) leaves its containers running, and they
# keep holding memory: remove only the containers of this Compose project before starting a new gate.
stale=$(docker ps -aq --filter "label=com.docker.compose.project=$(basename "$PWD" | tr "[:upper:]" "[:lower:]")" --filter "label=com.docker.compose.service" 2>/dev/null || :)
if [ -n "$stale" ]; then
  echo "Removing $(echo "$stale" | wc -w) leftover container(s) of an earlier gate."
  docker rm -f $stale >/dev/null 2>&1 || :
fi
# The gate needs room for a Maven container (limit 5 GiB) and two databases (1.5 GiB): refuse a Docker VM that is smaller.
docker_memory=$(docker info --format "{{.MemTotal}}" 2>/dev/null || echo 0)
min_memory=$((8 * 1024 * 1024 * 1024))
if [ "$docker_memory" -gt 0 ] && [ "$docker_memory" -lt "$min_memory" ]; then
  echo "Docker reports $docker_memory bytes of memory; the gate needs at least $min_memory (see docs/engineering/local-quality.md)." >&2
  exit 1
fi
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
