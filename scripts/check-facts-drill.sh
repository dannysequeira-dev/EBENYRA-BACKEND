#!/bin/sh
# Drill of the sandbox broker (ADR-028) over the shipped images, in a sandbox on which catalog-smoke.sh has run.
# It adds the broker, switches the services onto it and shows that the player view follows the board and the fixture:
# normally, after a broker restart, after a consumer restart, after the broker lost its log, after facts are delivered
# again, after the view is restored from a backup and after the publication database is restored. Nothing but the facts
# moves the view. Usage: sh scripts/check-facts-drill.sh <compose project>
set -eu
cd "$(dirname "$0")/.."
project=${1:?compose project name}
export MSYS_NO_PATHCONV=1
compose() {
  if [ -f .artifacts/recovery/public/recovery.env ]; then
    docker compose -p "$project" --env-file .artifacts/recovery/public/recovery.env \
      -f deploy/compose.sandbox.yaml -f deploy/compose.facts.yaml -f deploy/compose.facts-drill.yaml "$@"
  else
    docker compose -p "$project" -f deploy/compose.sandbox.yaml -f deploy/compose.facts.yaml \
      -f deploy/compose.facts-drill.yaml "$@"
  fi
}
fail() { echo "FACTS DRILL FAILURE: $*" >&2; exit 1; }
pass() { echo "ok - $*"; }

CLIENTS="event-lifecycle market-catalog pricing-engine market-publication experience-query"
TENANT=00000000-0000-4000-8000-000000000001
BOOK=00000000-0000-4000-8000-000000000002
TOKEN=synthetic-sandbox-catalog-operations-token
BOARD=http://market-publication:8080/internal/v1/board/events
EVENTS=http://event-lifecycle:8080/internal/v1/events

sql() { compose exec -T catalog-postgres psql -v ON_ERROR_STOP=1 -At -U catalog_admin -d "$1" -c "$2" | tr -d '\r'; }
call() {
  compose exec -T sports-catalog sh -c 'wget -S -q -O - "$@" 2>&1 || :' call "$@" | tr -d '\r'
}
# $1 url, $2 idempotency key, $3 the other members of the body
send() {
  answer=$(call --header "Authorization: Bearer $TOKEN" --header "Content-Type: application/json" \
    --post-data "{\"tenantId\":\"$TENANT\",\"bookId\":\"$BOOK\",\"idempotencyKey\":\"$2\",\"reason\":\"drill\"$3}" "$1")
  echo "$answer" | grep -q ' 200' || fail "$1 was refused: $answer"
}
# $1 description, $2 expected, the rest a command that prints the actual value
eventually() {
  what=$1
  expected=$2
  shift 2
  for _ in $(seq 1 90); do
    actual=$("$@" 2>/dev/null || :)
    if [ "$actual" = "$expected" ]; then
      pass "$what"
      return 0
    fi
    sleep 1
  done
  fail "$what: expected '$expected', the last answer was '$actual'"
}
view() { sql db_experience_query "SELECT $1 FROM board WHERE event_id = '$EVENT'"; }
revision() { sql db_market_publication "SELECT revision FROM event_board WHERE event_id = '$EVENT'"; }
# $1 ON_BOARD or OFF_BOARD, $2 a key of this drill
board() { send "$BOARD/$EVENT" "drill-$2-$STAMP" ",\"intent\":\"$1\",\"expectedRevision\":$(revision)"; }
broker() {
  compose up --detach --wait --wait-timeout 120 fact-broker >/dev/null 2>&1 || fail "the broker did not start"
}
topics() { compose run --rm -T fact-topics >/dev/null 2>&1 || fail "the topics and grants were not declared"; }

STAMP=$(date +%s)
EVENT=$(sql db_market_publication "SELECT event_id FROM event_board WHERE intent = 'ON_BOARD' LIMIT 1")
[ -n "$EVENT" ] || fail "no event is on the board; run catalog-smoke.sh first"

broker
topics
# shellcheck disable=SC2086
compose up --detach --wait --wait-timeout 180 $CLIENTS >/dev/null 2>&1 || fail "the services did not start with the broker"
eventually "the view is built from the board's snapshot when a consumer starts" ON_BOARD view intent

generation() { sql db_experience_query "SELECT generation FROM projection_state"; }
first=$(generation)
board OFF_BOARD off
eventually "a board command reaches the view through the broker" OFF_BOARD view intent

compose restart fact-broker >/dev/null 2>&1
broker
board ON_BOARD after-broker-restart
eventually "the view follows after a broker restart" ON_BOARD view intent

compose stop experience-query >/dev/null 2>&1
board OFF_BOARD while-consumer-down
compose up --detach --wait --wait-timeout 180 experience-query >/dev/null 2>&1 || fail "the consumer did not start"
eventually "a consumer reads what was stated while it was down" OFF_BOARD view intent

[ "$(generation)" = "$first" ] || fail "the view was rebuilt instead of reading the facts"
pass "both restarts were bridged by reading on, without a rebuild of the view"

old_topic=$(sql db_market_publication \
  "SELECT topic_id FROM consumer_position WHERE consumer = 'market-publication-board-1' LIMIT 1")
[ -n "$old_topic" ] || fail "the publication service holds no position for the fixture facts"
# A new container has an empty log and no topics, as after a lost or restored broker.
compose up --detach --force-recreate --wait --wait-timeout 120 fact-broker >/dev/null 2>&1 \
  || fail "the broker was not recreated"
topics
board ON_BOARD after-lost-log
eventually "consumers recover from the owner when the broker lost its log" ON_BOARD view intent
[ "$(generation)" -gt "$first" ] || fail "the view did not rebuild after the log was lost"
pass "the view rebuilt after the log was lost"

# The publication service first has to have recovered and be reading the new topic of the fixture owner.
relearned() { sql db_market_publication "SELECT bool_and(topic_id <> '$old_topic') FROM consumer_position
  WHERE consumer = 'market-publication-board-1'"; }
eventually "the publication service reads the new log" t relearned
sleep 10
status=$(sql db_event_lifecycle "SELECT revision FROM event WHERE id = '$EVENT'")
send "$EVENTS/$EVENT/status" "drill-suspend-$STAMP" ",\"expectedRevision\":$status,\"status\":\"SUSPENDED\""
eventually "a fixture status reaches the view through both consumers" SUSPENDED view sporting_status
# Recorded by the consumer of the fixture owner's facts, not by a renewal that asked the owner.
eventually "the publication service learned the status from the fact" event-lifecycle sql db_market_publication \
  "SELECT actor FROM event_board_change WHERE event_id = '$EVENT' AND sporting_status = 'SUSPENDED'
     ORDER BY revision LIMIT 1"

# The same facts delivered again change nothing: the position of the fixture consumer is put back to the start.
board_revision=$(revision)
changes() { sql db_market_publication "SELECT count(*) FROM event_board_change WHERE event_id = '$EVENT'"; }
read_to() { sql db_market_publication "SELECT sum(next_offset) FROM consumer_position
  WHERE consumer = 'market-publication-board-1'"; }
recorded=$(changes)
reached=$(read_to)
[ "$reached" -gt 0 ] || fail "nothing was read that could be delivered again"
redelivery=$(date -u +%Y-%m-%dT%H:%M:%SZ)
compose stop market-publication >/dev/null 2>&1
sql db_market_publication "UPDATE consumer_position SET next_offset = 0, leader_epoch = NULL
  WHERE consumer = 'market-publication-board-1'" >/dev/null
compose up --detach --wait --wait-timeout 180 market-publication >/dev/null 2>&1 \
  || fail "the publication service did not start"
eventually "the publication service reads the delivered facts again" "$reached" read_to
# Read again from the log: a recovery from the owner would end at the same position without proving anything.
if compose logs --since "$redelivery" market-publication 2>/dev/null | grep -q "cannot be continued from the held"; then
  fail "the publication service recovered instead of reading the facts again"
fi
[ "$(revision)" = "$board_revision" ] && [ "$(changes)" = "$recorded" ] || fail "a repeated fact changed the board"
[ "$(sql db_market_publication 'SELECT count(*) FROM fact_quarantine')" = 0 ] || fail "a repeated fact was quarantined"
pass "facts delivered again change and block nothing"

# A view restored from a backup holds older positions and reads on from them.
compose stop experience-query >/dev/null 2>&1
compose exec -T catalog-postgres pg_dump -U experience_query_backup --format=custom --file=/tmp/view.dump \
  db_experience_query || fail "the view could not be backed up"
compose up --detach --wait --wait-timeout 180 experience-query >/dev/null 2>&1 || fail "the consumer did not start"
board OFF_BOARD after-view-backup
eventually "the view moves on after its backup" OFF_BOARD view intent
compose stop experience-query >/dev/null 2>&1
sql postgres "DROP DATABASE db_experience_query WITH (FORCE)" >/dev/null
sql postgres "CREATE DATABASE db_experience_query OWNER experience_query_owner" >/dev/null
sql postgres "REVOKE CONNECT, TEMPORARY ON DATABASE db_experience_query FROM PUBLIC" >/dev/null
sql postgres "GRANT CONNECT ON DATABASE db_experience_query
  TO experience_query_app, experience_query_backup, experience_query_ro" >/dev/null
compose exec -T catalog-postgres pg_restore -U catalog_admin --exit-on-error --dbname=db_experience_query \
  /tmp/view.dump || fail "the view could not be restored"
[ "$(view intent)" = ON_BOARD ] || fail "the restored view is not the one that was backed up"
restored=$(generation)
compose up --detach --wait --wait-timeout 180 experience-query >/dev/null 2>&1 || fail "the consumer did not start"
eventually "a restored view reads on from its restored position and catches up" OFF_BOARD view intent
[ "$(generation)" = "$restored" ] || fail "the restored view was rebuilt instead of reading on"

# The publication database restored with the broker on (runbook, "After a restore of a database").
# The fixture is live again first: a suspended event is not put on the board.
status=$(sql db_event_lifecycle "SELECT revision FROM event WHERE id = '$EVENT'")
send "$EVENTS/$EVENT/status" "drill-resume-$STAMP" ",\"expectedRevision\":$status,\"status\":\"IN_PROGRESS\""
eventually "the fixture is live again" IN_PROGRESS view sporting_status
eventually "the publication service knows it" IN_PROGRESS sql db_market_publication \
  "SELECT sporting_status FROM event_board WHERE event_id = '$EVENT'"
# Publication is interrupted: the broker is down, so what is stated now is still to be sent when the backup is made.
pending() { sql db_market_publication "SELECT count(*) FROM outbox_pending"; }
eventually "nothing is left to send before the interruption" 0 pending
compose stop fact-broker >/dev/null 2>&1
board ON_BOARD unsent-at-backup
board OFF_BOARD unsent-at-backup-off
[ "$(pending)" -gt 0 ] || fail "nothing was waiting while the broker was down"
compose exec -T catalog-postgres pg_dump -U market_publication_backup --format=custom --file=/tmp/board.dump \
  db_market_publication || fail "the board could not be backed up"
compose start fact-broker >/dev/null 2>&1
broker
eventually "what waited is sent after the interruption" 0 pending
eventually "the view shows what was stated during the interruption" OFF_BOARD view intent
kept=$(revision)
board ON_BOARD after-board-backup
eventually "the view moves on after the board's backup" ON_BOARD view intent
compose stop market-publication >/dev/null 2>&1
sql postgres "DROP DATABASE db_market_publication WITH (FORCE)" >/dev/null
sql postgres "CREATE DATABASE db_market_publication OWNER market_publication_owner" >/dev/null
sql postgres "REVOKE CONNECT, TEMPORARY ON DATABASE db_market_publication FROM PUBLIC" >/dev/null
sql postgres "GRANT CONNECT ON DATABASE db_market_publication
  TO market_publication_app, market_publication_backup, market_publication_ro" >/dev/null
compose exec -T catalog-postgres pg_restore -U catalog_admin --exit-on-error --dbname=db_market_publication \
  /tmp/board.dump || fail "the board could not be restored"
[ "$(revision)" = "$kept" ] || fail "the restored board is not the one that was backed up"
OWNERS="probability_model sports_feed_adapter pricing_engine trading_operations"
for owner in $OWNERS; do
  sql "db_$owner" "DELETE FROM outbox_invalidation" >/dev/null
done
[ "$(pending)" -gt 0 ] || fail "the restored database marks nothing as waiting"
compose up --detach --wait --wait-timeout 180 market-publication >/dev/null 2>&1 \
  || fail "the publication service did not start on its restored database"
# The restored database still marks what waited at its backup; it is sent again and changes nothing twice.
eventually "the restored database's unsent facts are sent" 0 pending
for owner in $OWNERS; do
  eventually "$owner states its invalidations again" 0 sql "db_$owner" "SELECT count(*) FROM outbox_event o
    WHERE o.event_type IN ('ModelVersionRetired', 'FeedDegraded', 'PricingPolicyChanged', 'TradingSuspensionChanged')
      AND NOT EXISTS (SELECT 1 FROM outbox_invalidation a WHERE a.event_id = o.event_id)"
done
restored=$(generation)
answer=$(call --header "Authorization: Bearer $TOKEN" --post-data "" \
  http://experience-query:8080/internal/v1/projection/rebuild)
echo "$answer" | grep -q ' 200' || fail "the view rebuild was refused: $answer"
eventually "the rebuilt view shows the restored board, not what was stated after its backup" OFF_BOARD view intent
[ "$(generation)" -gt "$restored" ] || fail "the view was not rebuilt"
# The restored service gives the revision of the change that was lost to another one.
board ON_BOARD reused-revision
board OFF_BOARD reused-revision-off
eventually "the view follows the restored board through reused revisions" OFF_BOARD view intent
board ON_BOARD after-board-restore
eventually "no fact of before the restore wins" ON_BOARD view intent

unsent="SELECT count(*) FROM outbox_event o WHERE NOT EXISTS (SELECT 1 FROM outbox_delivery d WHERE d.event_id = o.event_id)
     AND NOT EXISTS (SELECT 1 FROM outbox_exclusion x WHERE x.event_id = o.event_id)"
for owner in event_lifecycle market_catalog pricing_engine market_publication; do
  eventually "no marker of $owner is left" 0 sql "db_$owner" "SELECT count(*) FROM outbox_pending"
done
for owner in event_lifecycle market_catalog pricing_engine market_publication; do
  eventually "no fact of $owner is left unsent" 0 sql "db_$owner" "$unsent"
done
for owner in event_lifecycle market_catalog; do
  [ "$(sql "db_$owner" "SELECT count(*) > 0 FROM outbox_delivery")" = t ] || fail "$owner sent nothing with its login"
done
pass "the fixture and market owners send with their logins"

# shellcheck disable=SC2086
if compose logs $CLIENTS fact-broker 2>/dev/null | grep -Eq 'synthetic-facts-[a-z-]+-secret|-(app|owner)-synthetic'; then
  fail "a credential appears in the logs"
fi
pass "no credential in the logs of the broker or of its clients"
echo "Facts drill passed."
