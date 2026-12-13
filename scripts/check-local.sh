#!/bin/sh
set -eu
top=$(git rev-parse --show-toplevel) || { echo "Not inside a git work tree." >&2; exit 1; }
cd "$top" || { echo "Cannot enter $top." >&2; exit 1; }
if [ -d .github/workflows ]; then
  workflows=$(find .github/workflows -type f -print) || { echo "find failed; .github/workflows cannot be inspected." >&2; exit 1; }
  [ -z "$workflows" ] || { echo "GitHub Actions are prohibited." >&2; exit 1; }
fi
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
# git ls-files runs on its own, so that its failure is an error and not an empty list of scripts to check.
scripts=$(git ls-files --cached --others --exclude-standard '*.sh') || { echo "git ls-files failed; the shell scripts cannot be listed." >&2; exit 1; }
for script in $scripts; do
  sh -n "$script" || { echo "Shell syntax error in $script" >&2; exit 1; }
done
# The checked-publication workflow (pre-push evidence, push-checked) is itself part of the gate.
sh tests/hooks/run.sh
# The optional graph helper is tested with a stub: the gate neither needs nor runs Graphify.
sh tests/graphify/run.sh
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
# git ls-files runs on its own: its failure must be an error, not "no application files".
tracked=$(git ls-files) || { echo "git ls-files failed; the application files cannot be listed." >&2; exit 1; }
if has_service test; then
  trap 'docker compose down --remove-orphans >/dev/null 2>&1 || :' EXIT
  # A fresh database per run: stale schemas must never make a test pass.
  docker compose rm --stop --force --volumes test-db test-control-db >/dev/null 2>&1 || :
  docker compose run --rm test
elif printf '%s\n' "$tracked" | grep -Eq '(^|/)(pom\.xml|build\.gradle(\.kts)?|go\.mod|Cargo\.toml|[^/]+\.csproj|package\.json)$|\.(java|go|rs|cs)$'; then
  echo "Application files detected but Compose test service missing." >&2
  exit 1
else
  echo "Documentation-only phase: no application tests exist."
fi
echo "Available local quality gates passed."
