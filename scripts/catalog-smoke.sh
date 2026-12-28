#!/bin/sh
# Smoke and restore drill of sports, events, markets and the board in a running sandbox. Called by check-images.sh.
# One manual workflow from a sport to a defined market over the shipped images, network isolation, a logical
# dump, drop and restore of each of the catalog cluster databases, the pricing ones included, and the same answers afterwards: the replayed commands,
# the live list, the market and the identities of the facts. Usage: sh scripts/catalog-smoke.sh <compose project>
#
# This proves the logical procedure on synthetic data, one database at a time. It claims no consistency across
# the four databases, point-in-time recovery or RPO/RTO (gate G6).
set -eu
cd "$(git rev-parse --show-toplevel)"
project=${1:?compose project name}
export MSYS_NO_PATHCONV=1
compose() {
  if [ -f .artifacts/recovery/public/recovery.env ]; then
    docker compose -p "$project" --env-file .artifacts/recovery/public/recovery.env -f deploy/compose.sandbox.yaml "$@"
  else
    docker compose -p "$project" -f deploy/compose.sandbox.yaml "$@"
  fi
}
fail() { echo "CATALOG SMOKE FAILURE: $*" >&2; exit 1; }
pass() { echo "ok - $*"; }

SERVICES="sports-catalog event-lifecycle market-catalog market-publication"
TENANT=00000000-0000-4000-8000-000000000001
BOOK=00000000-0000-4000-8000-000000000002
QUERY="tenantId=$TENANT&bookId=$BOOK"
TOKEN=synthetic-sandbox-catalog-operations-token

# An HTTP call from inside the catalog network: status headers and body.
call() {
  compose exec -T sports-catalog sh -c 'wget -S -q -O - "$@" 2>&1 || :' call "$@" | tr -d '\r'
}
read_() { call --header "Authorization: Bearer $TOKEN" "$1"; }
# $1 url, $2 idempotency key, $3 the other members of the body
send() {
  call --header "Authorization: Bearer $TOKEN" --header "Content-Type: application/json" \
    --post-data "{\"tenantId\":\"$TENANT\",\"bookId\":\"$BOOK\",\"idempotencyKey\":\"$2\",\"reason\":\"smoke\"$3}" "$1"
}
created() {
  answer=$(send "$@")
  echo "$answer" | grep -q ' 200' || fail "$1 was refused: $answer"
  echo "$answer" | grep -o '"id":"[0-9a-f-]*"' | head -n 1 | cut -d'"' -f4
}

CATALOG=http://sports-catalog:8080/internal/v1/catalog
EVENTS=http://event-lifecycle:8080/internal/v1/events
MARKETS=http://market-catalog:8080/internal/v1

# $1 collection, $2 code, $3 definition, $4 parent; prints the identity of the active entry
active() {
  parent=""
  if [ -n "${4:-}" ]; then parent=",\"parentId\":\"$4\""; fi
  entry=$(created "$CATALOG/$1" "create-$2" ",\"code\":\"$2\",\"name\":\"$2\",\"definition\":$3$parent")
  send "$CATALOG/$1/$entry/revisions/1/activation" "activate-$2" "" | grep -q ' 200' || fail "activation of $2 failed"
  echo "$entry"
}

out=$(call "http://sports-catalog:8080/internal/v1/catalog/sports?$QUERY")
echo "$out" | grep -q ' 401' || fail "an unauthenticated catalog call was not refused: $out"

PERIOD='{"code":"REGULATION","ordinal":1,"clock":"ELAPSED"}'
SPORT=$(active sports SMOKE "{\"scoring\":{\"unit\":\"GOALS\",\"value\":\"COUNT\"},\"periods\":[$PERIOD],\"eventTypes\":[],\"statistics\":[]}")
HOME_=$(active participants SMOKE-ARG '{"type":"TEAM","rosterIds":[]}' "$SPORT")
AWAY=$(active participants SMOKE-GER '{"type":"TEAM","rosterIds":[]}' "$SPORT")
COMPETITION=$(active competitions SMOKE-CUP '{}' "$SPORT")
SEASON=$(active seasons SMOKE-2027 "{\"participantIds\":[\"$HOME_\",\"$AWAY\"]}" "$COMPETITION")

ref() { echo "{\"id\":\"$1\",\"revision\":1}"; }
FIXTURE_BODY=",\"fixtureKey\":\"smoke-fixture\",\"sport\":$(ref "$SPORT"),\"competition\":$(ref "$COMPETITION"),\"season\":$(ref "$SEASON"),\"participants\":[{\"id\":\"$HOME_\",\"revision\":1,\"role\":\"HOME\"},{\"id\":\"$AWAY\",\"revision\":1,\"role\":\"AWAY\"}],\"scheduledStart\":\"2027-06-01T18:00:00Z\""
EVENT=$(created "$EVENTS" smoke-fixture "$FIXTURE_BODY")
created "$EVENTS/$EVENT/status" smoke-scheduled ',"expectedRevision":1,"status":"SCHEDULED"' >/dev/null
created "$EVENTS/$EVENT/status" smoke-live ',"expectedRevision":2,"status":"IN_PROGRESS"' >/dev/null

TYPE=$(created "$MARKETS/market-types" smoke-type ',"code":"SMOKE-WINNER","name":"winner","content":{"type":{"specifiers":[],"participants":"SIDES","outcomes":["DRAW"]}}')
created "$MARKETS/market-types/$TYPE/revisions/1/activation" smoke-type-active "" >/dev/null
TEMPLATE=$(created "$MARKETS/market-templates" smoke-template ",\"code\":\"SMOKE-WINNER\",\"name\":\"winner\",\"content\":{\"template\":{\"typeId\":\"$TYPE\",\"typeRevision\":1,\"sportId\":\"$SPORT\",\"sportRevision\":1,\"periods\":[\"REGULATION\"],\"eventTypes\":[],\"statistics\":[],\"ruleContractId\":\"SYNTHETIC-RULE\",\"ruleContractVersion\":1}}")
created "$MARKETS/market-templates/$TEMPLATE/revisions/1/activation" smoke-template-active "" >/dev/null
MARKET_BODY=",\"eventId\":\"$EVENT\",\"templateId\":\"$TEMPLATE\",\"periodCode\":\"REGULATION\",\"specifiers\":[],\"selections\":[{\"participantId\":\"$HOME_\"},{\"participantId\":\"$AWAY\"},{\"outcome\":\"DRAW\"}],\"define\":true"
MARKET=$(created "$MARKETS/markets" smoke-market "$MARKET_BODY")

BOARD=http://market-publication:8080/internal/v1/board/events
send "$BOARD/$EVENT" smoke-board ',"intent":"ON_BOARD","expectedRevision":0' | grep -q ' 200' \
  || fail "the event could not be put on the board"
board() { read_ "$BOARD/$EVENT?$QUERY" | tail -n 1 | grep -o '"intent":"[A-Z_]*","revision":[0-9]*'; }
body() { echo "$1" | tail -n 1; }
live() { body "$(read_ "$EVENTS?$QUERY&view=LIVE&sportId=$SPORT")"; }
market() { body "$(read_ "$MARKETS/markets/$MARKET?$QUERY")"; }
history_() { body "$(read_ "$EVENTS/$EVENT/history?$QUERY")"; }
live | grep -q "$EVENT" || fail "the live fixture is not listed"
market | grep -q '"state":"DEFINED"' || fail "the market is not defined"
pass "a manual workflow from sport to defined market works over the shipped images"

# Succeeds when the first container can open a TCP connection to the database port of the second.
reaches() { compose exec -T "$1" nc -z -w 3 "$2" 5432 >/dev/null 2>&1; }
for s in $SERVICES; do
  reaches "$s" catalog-postgres || fail "$s cannot reach its own cluster"
  if reaches "$s" postgres; then fail "$s can reach the financial cluster"; fi
  if reaches "$s" control-postgres; then fail "$s can reach the control cluster"; fi
done
for s in wallet ledger transactions reconciliation recovery-control; do
  if reaches "$s" catalog-postgres; then fail "$s can reach the catalog cluster"; fi
done
pass "the catalog cluster and the financial and control clusters do not reach each other's services"

live_before=$(live)
market_before=$(market)
history_before=$(history_)
board_before=$(board)

DATABASES="sports_catalog event_lifecycle market_catalog market_publication"
psql_admin() {
  database=$1
  shift
  compose exec -T catalog-postgres psql -v ON_ERROR_STOP=1 -At -U catalog_admin -d "$database" "$@" | tr -d '\r'
}
# Row count and an order-independent content digest of every table, flyway history included, and the triggers.
fingerprint() {
  for table in $(psql_admin "$1" -c "SELECT tablename FROM pg_tables WHERE schemaname = 'public' ORDER BY 1"); do
    psql_admin "$1" -c "SELECT '$table', count(*),
      coalesce(md5(string_agg(md5(t::text), '' ORDER BY md5(t::text))), '-') FROM \"$table\" t"
  done
  psql_admin "$1" -c "SELECT 'triggers', count(*) FROM pg_trigger WHERE NOT tgisinternal AND tgenabled = 'O'"
}

compose stop --timeout 30 $SERVICES >/dev/null 2>&1
for name in $DATABASES; do
  db="db_$name"
  before=$(fingerprint "$db")
  [ "$(psql_admin "$db" -c 'SELECT count(*) FROM outbox_event')" -gt 0 ] || fail "$db has no facts to restore"
  [ "$(psql_admin "$db" -c 'SELECT count(*) FROM command_receipt')" -gt 0 ] || fail "$db has no receipts to restore"
  compose exec -T catalog-postgres pg_dump -U "${name}_backup" --format=custom --file="/tmp/$db.dump" "$db"
  psql_admin postgres -c "DROP DATABASE $db WITH (FORCE)" >/dev/null
  psql_admin postgres -c "CREATE DATABASE $db OWNER ${name}_owner" >/dev/null
  psql_admin postgres -c "REVOKE CONNECT, TEMPORARY ON DATABASE $db FROM PUBLIC" \
    -c "GRANT CONNECT ON DATABASE $db TO ${name}_app, ${name}_backup, ${name}_ro" >/dev/null
  compose exec -T catalog-postgres pg_restore -U catalog_admin --exit-on-error --dbname="$db" "/tmp/$db.dump"
  compose exec -T catalog-postgres rm -f "/tmp/$db.dump"
  [ "$before" = "$(fingerprint "$db")" ] || fail "$db differs after restore"
  for other in $DATABASES; do
    [ "$other" = "$name" ] && continue
    allowed=$(psql_admin postgres -c "SELECT has_database_privilege('${name}_app', 'db_$other', 'CONNECT')")
    [ "$allowed" = f ] || fail "${name}_app can reach db_$other after restore"
  done
  echo "restored $db"
done
compose up --detach --wait --wait-timeout 180 $SERVICES >/dev/null 2>&1 \
  || fail "services did not become ready on the restored databases"

[ "$(live)" = "$live_before" ] || fail "the live list differs after restore"
[ "$(market)" = "$market_before" ] || fail "the market differs after restore"
[ "$(history_)" = "$history_before" ] || fail "the history differs after restore"
[ "$(board)" = "$board_before" ] || fail "the board differs after restore"
# The receipts survived: the same commands answer as before and write nothing.
facts() { psql_admin "$1" -c 'SELECT count(*) FROM outbox_event'; }
events_facts=$(facts db_event_lifecycle)
market_facts=$(facts db_market_catalog)
[ "$(created "$EVENTS" smoke-fixture "$FIXTURE_BODY")" = "$EVENT" ] || fail "the fixture command was not replayed"
[ "$(created "$MARKETS/markets" smoke-market "$MARKET_BODY")" = "$MARKET" ] || fail "the market command was not replayed"
[ "$(facts db_event_lifecycle)" = "$events_facts" ] || fail "a replay wrote a fixture fact"
[ "$(facts db_market_catalog)" = "$market_facts" ] || fail "a replay wrote a market fact"
pass "each database of the catalog cluster restored with identical data; history, live list, market and receipts answer as before"

# Replaying receipts proves persistence, not restored write access, constraints or sequences.
# Execute fresh commands with new keys through each actual service, then check their committed facts.
catalog_facts=$(facts db_sports_catalog)
RESTORED_SPORT=$(active sports SMOKE-RESTORED "{\"scoring\":{\"unit\":\"GOALS\",\"value\":\"COUNT\"},\"periods\":[$PERIOD],\"eventTypes\":[],\"statistics\":[]}")
[ -n "$RESTORED_SPORT" ] && [ "$RESTORED_SPORT" != "$SPORT" ] || fail "no new sport after restore"
body "$(read_ "$CATALOG/sports/$RESTORED_SPORT?$QUERY")" | grep -q '"activeRevision":1' || fail "new sport not active"

RESTORED_FIXTURE_BODY=$(printf '%s' "$FIXTURE_BODY" | sed 's/smoke-fixture/smoke-restored-fixture/')
RESTORED_EVENT=$(created "$EVENTS" smoke-restored-fixture "$RESTORED_FIXTURE_BODY")
[ -n "$RESTORED_EVENT" ] && [ "$RESTORED_EVENT" != "$EVENT" ] || fail "no new fixture after restore"
created "$EVENTS/$RESTORED_EVENT/status" smoke-restored-scheduled ',"expectedRevision":1,"status":"SCHEDULED"' >/dev/null
created "$EVENTS/$RESTORED_EVENT/status" smoke-restored-live ',"expectedRevision":2,"status":"IN_PROGRESS"' >/dev/null
live | grep -q "$RESTORED_EVENT" || fail "new fixture is not live after restore"

RESTORED_MARKET_BODY=$(printf '%s' "$MARKET_BODY" | sed "s/$EVENT/$RESTORED_EVENT/")
RESTORED_MARKET=$(created "$MARKETS/markets" smoke-restored-market "$RESTORED_MARKET_BODY")
[ -n "$RESTORED_MARKET" ] && [ "$RESTORED_MARKET" != "$MARKET" ] || fail "no new market after restore"
body "$(read_ "$MARKETS/markets/$RESTORED_MARKET?$QUERY")" | grep -q '"state":"DEFINED"' || fail "new market not defined"

[ "$(facts db_sports_catalog)" -eq "$((catalog_facts + 2))" ] || fail "new sport facts not committed after restore"
[ "$(facts db_event_lifecycle)" -eq "$((events_facts + 3))" ] || fail "new fixture facts not committed after restore"
[ "$(facts db_market_catalog)" -eq "$((market_facts + 4))" ] || fail "new market facts not committed after restore"
pass "each restored catalog database accepts fresh commands and commits new facts"

# The pricing, model, feed and trading databases (ADR-028 owners' own data): one write through each service, the same
# dump, drop and restore, the same content, and a further write through each restored service.
PRICING_SERVICES="probability-model pricing-engine sports-feed-adapter trading-operations"
# $1 url, $2 idempotency key or "-" for a command that takes a version instead, $3 the other members of the body
write() {
  key=""
  [ "$2" = - ] || key="\"idempotencyKey\":\"$2\","
  answer=$(call --header "Authorization: Bearer $TOKEN" --header "Content-Type: application/json" \
    --post-data "{\"tenantId\":\"$TENANT\",\"bookId\":\"$BOOK\",$key\"reason\":\"drill\"$3}" "$1")
  echo "$answer" | grep -q ' 200' || fail "$1 was refused: $answer"
}
model() { write http://probability-model:8080/internal/v1/models "drill-model-$1" ",\"name\":\"drill-$1\""; }
policy() {
  write http://pricing-engine:8080/internal/v1/pricing-policies - ",\"expectedVersion\":$1,\"policy\":{\
\"margin\":\"1/20\",\"minOverround\":\"0/1\",\"maxOverround\":\"1/10\",\"minFactor\":\"101/100\",\
\"maxFactor\":\"101/1\",\"maxMove\":\"1/2\",\"maxReferenceOverround\":\"3/20\",\"maxAgeSeconds\":300,\
\"ladderVersion\":\"synthetic-american/1\",\"rounding\":\"DOWN\",\"maxLine\":\"100/1\",\"strategies\":[\"MANUAL\"],\
\"maxCalibrationShift\":\"1/5\",\"markets\":[{\"templateId\":\"$TEMPLATE\",\"templateRevision\":1,\"rule\":\"THREE_WAY\"}]}"
}
mapping() {
  write http://sports-feed-adapter:8080/internal/v1/feed/mappings - ",\"mapping\":{\
\"providerId\":\"synthetic-reference-a\",\"streamId\":\"drill\",\"externalEventId\":\"e\",\"externalMarketId\":\"m\",\
\"version\":$1,\"marketId\":\"$MARKET\",\"marketRevision\":2,\"eventId\":\"$EVENT\",\"eventRevision\":3,\
\"selections\":{\"h\":\"PARTICIPANT:$HOME_\",\"a\":\"PARTICIPANT:$AWAY\",\"d\":\"OUTCOME:DRAW\"}}"
}
profile() {
  write http://trading-operations:8080/internal/v1/trading/line-profiles - \
    ",\"profileId\":\"$1\",\"kind\":\"$2\",\"name\":\"drill-$2\",\"active\":true,\"expectedVersion\":0"
}

compose up --detach --wait --wait-timeout 180 $PRICING_SERVICES >/dev/null 2>&1 \
  || fail "the pricing services did not become ready"
model before
policy 0
mapping 1
profile 00000000-0000-4000-8000-0000000000a1 MAIN
# Each database with the table that shows the write above.
PRICING_DATABASES="probability_model:model pricing_engine:pricing_policy sports_feed_adapter:feed_mapping trading_operations:trading_line_profile"
rows() { psql_admin "db_$1" -c "SELECT count(*) FROM $2"; }

compose stop --timeout 30 $PRICING_SERVICES >/dev/null 2>&1
for pair in $PRICING_DATABASES; do
  name=${pair%:*}
  db="db_$name"
  [ "$(rows "$name" "${pair#*:}")" -gt 0 ] || fail "$db has nothing to restore"
  before=$(fingerprint "$db")
  compose exec -T catalog-postgres pg_dump -U "${name}_backup" --format=custom --file="/tmp/$db.dump" "$db"
  psql_admin postgres -c "DROP DATABASE $db WITH (FORCE)" >/dev/null
  psql_admin postgres -c "CREATE DATABASE $db OWNER ${name}_owner" >/dev/null
  psql_admin postgres -c "REVOKE CONNECT, TEMPORARY ON DATABASE $db FROM PUBLIC" \
    -c "GRANT CONNECT ON DATABASE $db TO ${name}_app, ${name}_backup, ${name}_ro" >/dev/null
  compose exec -T catalog-postgres pg_restore -U catalog_admin --exit-on-error --dbname="$db" "/tmp/$db.dump"
  compose exec -T catalog-postgres rm -f "/tmp/$db.dump"
  [ "$before" = "$(fingerprint "$db")" ] || fail "$db differs after restore"
  for other in $DATABASES $PRICING_DATABASES; do
    other=${other%:*}
    [ "$other" = "$name" ] && continue
    allowed=$(psql_admin postgres -c "SELECT has_database_privilege('${name}_app', 'db_$other', 'CONNECT')")
    [ "$allowed" = f ] || fail "${name}_app can reach db_$other after restore"
  done
  echo "restored $db"
done
compose up --detach --wait --wait-timeout 180 $PRICING_SERVICES >/dev/null 2>&1 \
  || fail "the pricing services did not become ready on the restored databases"

models_before=$(rows probability_model model)
policies_before=$(rows pricing_engine pricing_policy)
mappings_before=$(rows sports_feed_adapter feed_mapping)
profiles_before=$(rows trading_operations trading_line_profile)
# The key of before the dump is answered again and adds nothing.
model before
[ "$(rows probability_model model)" -eq "$models_before" ] || fail "a replayed model command added a model"
model after
policy 1
mapping 2
profile 00000000-0000-4000-8000-0000000000a2 ALTERNATE
[ "$(rows probability_model model)" -eq "$((models_before + 1))" ] || fail "no new model after restore"
[ "$(rows pricing_engine pricing_policy)" -eq "$((policies_before + 1))" ] || fail "no new policy version after restore"
[ "$(rows sports_feed_adapter feed_mapping)" -eq "$((mappings_before + 1))" ] || fail "no new mapping after restore"
[ "$(rows trading_operations trading_line_profile)" -eq "$((profiles_before + 1))" ] || fail "no new profile after restore"
pass "the pricing, model, feed and trading databases restored with identical data and accept new writes"
