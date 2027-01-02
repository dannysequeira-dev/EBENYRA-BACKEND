#!/bin/sh
# Refuses the rollback of trading-operations while work waits for confirmation: an earlier image does not know
# trading_responsibility and would run it again under its old author. Read only; it stops nothing itself.
# Usage: EBENYRA_TRADING_URL=... EBENYRA_OPERATIONS_TOKEN=... sh scripts/trading-rollback-check.sh tenant/book...
set -eu

[ "$#" -gt 0 ] || { echo "usage: $0 tenantId/bookId..." >&2; exit 2; }
: "${EBENYRA_TRADING_URL:?}" "${EBENYRA_OPERATIONS_TOKEN:?}"

blocked=0
for scope in "$@"; do
    # The token goes to curl on its input, so it is in no process list.
    answer=$(printf 'Authorization: Bearer %s\n' "$EBENYRA_OPERATIONS_TOKEN" |
        curl --silent --show-error --fail --max-time 30 --header @- \
            "$EBENYRA_TRADING_URL/internal/v1/trading/standing-work?tenantId=${scope%/*}&bookId=${scope#*/}&state=NEEDS_CONFIRMATION") ||
        { echo "$scope: the standing work cannot be read; do not roll back" >&2; exit 1; }
    case $answer in
        '{"data":[]}') echo "$scope: nothing waits" ;;
        '{"data":['*) echo "$scope: work waits for confirmation; stop it with the existing stop commands" >&2
            blocked=1 ;;
        *) echo "$scope: unexpected answer; do not roll back" >&2; exit 1 ;;
    esac
done
exit "$blocked"
