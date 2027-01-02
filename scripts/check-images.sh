#!/bin/sh
# Image gate: build every deployable image, boot the synthetic sandbox, smoke test it from outside
# the application code, scan the images and write SBOMs. Run by scripts/push-checked.sh before a push.
set -eu
top=$(git rev-parse --show-toplevel) || { echo "Not inside a git work tree." >&2; exit 1; }
cd "$top" || { echo "Cannot enter $top." >&2; exit 1; }

TRIVY=aquasec/trivy@sha256:8f6bb947dbc528902e11f2f5be52f7b519f6a39d5d148f41166f2040499768fb
SERVICES="wallet ledger transactions reconciliation recovery-control tenancy-policy identity player-account sports-catalog event-lifecycle market-catalog probability-model pricing-engine sports-feed-adapter trading-operations market-publication experience-query api-gateway websocket-gateway"
# The sandbox is opened with keys that are generated here, each run, and never committed. They live
# in this directory until the run ends.
RECOVERY=.artifacts/recovery
MAVEN=maven@sha256:93b8a14ea2f412782e4e842651273b4d903e35cc496284f178fbbe2d67d00976 # maven:3.9-eclipse-temurin-25
# A dedicated project name, so tearing down never touches a developer's running sandbox.
compose() {
  if [ -f "$RECOVERY/public/recovery.env" ]; then
    docker compose -p ebenyra-smoke --env-file "$RECOVERY/public/recovery.env" -f deploy/compose.sandbox.yaml "$@"
  else
    docker compose -p ebenyra-smoke -f deploy/compose.sandbox.yaml "$@"
  fi
}
fail() { echo "SMOKE FAILURE: $*" >&2; exit 1; }
pass() { echo "ok - $*"; }
cleanup() {
  compose down --volumes --remove-orphans >/dev/null 2>&1 || :
  rm -rf "$RECOVERY" 2>/dev/null || :
  # Directories made by a container user that is not this one cannot always be removed from here.
  if [ -d "$RECOVERY" ]; then
    MSYS_NO_PATHCONV=1 docker run --rm -v "$(pwd -W 2>/dev/null || pwd)/.artifacts:/a" "$MAVEN" rm -rf /a/recovery || :
    rm -rf "$RECOVERY" 2>/dev/null || :
  fi
}
trap cleanup EXIT
cleanup
mkdir -p "$RECOVERY"
here=$(pwd -W 2>/dev/null || pwd)
# One step of the bootstrap in a container of its own, with only the directories that the step needs. The
# first argument is the network ("none" when the step talks to nothing), then pairs of "<subdirectory>:<mode>",
# then "--", then the arguments of the program. The program is a read-only mount; it runs as this user, so that
# the files it makes are ours (the owner modes of the keys then mean what they say).
bootstrap_step() {
  network=$1
  shift
  mounts=""
  while [ "$1" != "--" ]; do
    mounts="$mounts -v $here/$RECOVERY/${1%:*}:/out/${1%:*}:${1#*:}"
    shift
  done
  shift
  # shellcheck disable=SC2086
  MSYS_NO_PATHCONV=1 docker run --rm --network "$network" --user "$(id -u):$(id -g)" \
    -v "$here/scripts/recovery-bootstrap:/src:ro" $mounts "$MAVEN" java /src/RecoveryBootstrap.java "$@"
}
bootstrap_keys() {
  MSYS_NO_PATHCONV=1 docker run --rm --user "$(id -u):$(id -g)" -v "$here/scripts/recovery-bootstrap:/src:ro" \
    -v "$here/$RECOVERY:/out" "$MAVEN" java /src/RecoveryBootstrap.java keys /out
}
bootstrap_keys >/dev/null || fail "the sandbox keys could not be generated"

compose build
compose up --detach --wait --wait-timeout 180 $SERVICES prometheus tempo grafana

for s in $SERVICES; do
  user=$(docker image inspect --format '{{.Config.User}}' "ebenyra/$s:local")
  [ "$user" = "10001:10001" ] || fail "$s image runs as '$user'"
  uid=$(compose exec -T "$s" id -u | tr -d '\r')
  [ "$uid" = "10001" ] || fail "$s process runs as uid $uid"
done
pass "every image runs as the non-root user and reports ready"

# Every service starts fenced. The real control plane opens the deployment: two roots sign the trust
# document, two authorities approve the evidence, and each service verifies the opening itself.
#
# Each step is a container of its own that mounts only what it needs: a root key for the root that signs, an
# authority key for the authority that signs, and nothing secret for the steps that talk to the control plane.
# No step holds two roots, both authorities, or any credential but its own, except the stand-in for the
# evidence of Transactions and Reconciliation, which holds those two credentials and no key.
URL=http://recovery-control:8080
NET=ebenyra-smoke_lease
step_failed() { fail "the sandbox could not be opened: $1"; }
bootstrap_step none work:rw public:ro -- trust-document /out || step_failed trust-document
bootstrap_step none work:rw public:ro roots/technical:ro -- sign-trust /out technical || step_failed sign-trust
bootstrap_step none work:rw public:ro roots/financial:ro -- sign-trust /out financial || step_failed sign-trust
bootstrap_step "$NET" work:rw public:ro -- submit-trust /out "$URL" || step_failed submit-trust
bootstrap_step "$NET" work:rw -- initiate /out "$URL" || step_failed initiate
bootstrap_step "$NET" work:rw -- declare /out "$URL" || step_failed declare
bootstrap_step "$NET" work:rw -- advance /out "$URL" REASSERTING || step_failed advance
bootstrap_step "$NET" work:rw -- stand-in-evidence /out "$URL" reassertion || step_failed stand-in-evidence
bootstrap_step "$NET" work:rw -- advance /out "$URL" RECONCILING || step_failed advance
bootstrap_step "$NET" work:rw -- stand-in-evidence /out "$URL" run || step_failed stand-in-evidence
bootstrap_step "$NET" work:rw -- advance /out "$URL" AWAITING_AUTHORIZATION || step_failed advance
bootstrap_step "$NET" work:rw -- binding /out "$URL" || step_failed binding
bootstrap_step none work:rw authorities/technical:ro -- sign-approval /out technical || step_failed sign-approval
bootstrap_step none work:rw authorities/financial:ro -- sign-approval /out financial || step_failed sign-approval
bootstrap_step "$NET" work:rw -- submit-approvals /out "$URL" || step_failed submit-approvals
bootstrap_step "$NET" work:rw -- reopen /out "$URL" || step_failed reopen
pass "the sandbox is opened through the control plane with keys generated for this run, one container per step"

# Least privilege of the sandbox credentials. The control plane mounts the state key and nothing else, so it
# cannot read a root or an authority key, and two-of-two means two holders.
files=$(compose exec -T recovery-control sh -c \
  'find / \( -path /proc -o -path /sys -o -path /dev \) -prune -o -name "*.der" -print 2>/dev/null' \
  | tr -d '\r' | sort | tr '\n' ' ')
[ "$files" = "/run/recovery/state.der " ] || fail "the control plane container holds key files other than the state key: $files"
listed=$(compose exec -T recovery-control sh -c 'ls -A /run/recovery' | tr -d '\r' | tr '\n' ' ')
[ "$listed" = "state.der " ] || fail "the control plane mount holds more than the state key: $listed"
for denied in /run/recovery/../roots /run/recovery/../authorities /run/recovery/roots/technical/key.der \
  /run/recovery/authorities/financial/key.der /out /artifacts; do
  # test -r is true for any path that exists and can be read, and false for one that is absent or denied: the
  # directory and the key file under it are each asserted not readable by the user of the container.
  for target in "$denied" "$denied/key.der"; do
    if compose exec -T recovery-control sh -c "test -r '$target'"; then
      fail "the control plane container can read $target"
    fi
  done
done
mounts=$(docker inspect --format '{{range .Mounts}}{{.Destination}} {{end}}' "$(compose ps --quiet recovery-control)")
case "$mounts" in
  *"/run/recovery "*) : ;;
  *) fail "the control plane does not mount the state key: $mounts" ;;
esac
[ "$(echo "$mounts" | wc -w | tr -d ' ')" = "1" ] || fail "the control plane mounts more than the state key: $mounts"
# The private keys are owner-only wherever the host has owners. A host without them (Windows) has no modes to read.
if [ "$(uname -s | cut -c1-5)" != "MINGW" ] && [ "$(uname -s | cut -c1-6)" != "CYGWIN" ]; then
  for k in roots/technical roots/financial authorities/technical authorities/financial; do
    mode=$(stat -c %a "$RECOVERY/$k/key.der" 2>/dev/null || stat -f %Lp "$RECOVERY/$k/key.der")
    [ "$mode" = "600" ] || fail "$k/key.der has mode $mode, not 600"
  done
fi
# The bootstrap holds each credential only where its step needs it: the evidence credentials of Transactions and
# Reconciliation appear only between the stand-in markers, and the step script never names them.
outside=$(awk '/BEGIN STAND-IN EVIDENCE/{skip=1} /END STAND-IN EVIDENCE/{skip=0; next} !skip' \
  scripts/recovery-bootstrap/RecoveryBootstrap.java | grep -c 'recovery-transactions\|recovery-reconciliation' || :)
[ "$outside" = "0" ] || fail "the bootstrap names an evidence credential outside the stand-in"
inside=$(awk '/BEGIN STAND-IN EVIDENCE/{skip=1;next} /END STAND-IN EVIDENCE/{skip=0} skip' \
  scripts/recovery-bootstrap/RecoveryBootstrap.java | grep -c 'recovery-transactions\|recovery-reconciliation' || :)
[ "$inside" -ge 2 ] || fail "the stand-in markers of the bootstrap no longer surround the evidence credentials"
pass "the control plane mounts only the state key; every root and authority key is read by one step only; evidence credentials are confined to the stand-in"

# The coordinated backup, its registration with the real control plane and a restore, with the real
# scripts. It runs before the smoke checks below, because they write to the owners directly, with
# operations that Transactions does not know. A coordinated backup of that state is refused, which
# is what it is for. The shipped Transactions artifact refuses intents, so this drill backs up an
# empty ledger of operations: it proves the procedure, not the content.
sh scripts/dr/dr-drill.sh ebenyra-smoke

# Runs an HTTP call from inside the sandbox network and prints status and body.
call() {
  compose exec -T wallet sh -c 'wget -S -q -O - "$@" 2>&1 || :' call "$@" | tr -d '\r'
}
SCOPE='"tenantId":"00000000-0000-4000-8000-000000000001","bookId":"00000000-0000-4000-8000-000000000002"'

out=$(call "http://ledger:8080/internal/v1/journals/00000000-0000-4000-8000-000000000003")
echo "$out" | grep -q ' 401' || fail "unauthenticated ledger call was not refused: $out"
pass "unauthenticated calls are refused"

# The gateways are the services with published ports. The API gateway: it admits listed routes of the caller's audience and nothing else.
# TLS at the edge with the synthetic certificate that the gateway made at its start; it is trusted for these calls only.
edge_ca=$(mktemp)
MSYS_NO_PATHCONV=1 compose exec -T api-gateway keytool -exportcert -rfc -alias edge -keystore /tmp/edge.p12 \
  -storepass synthetic-sandbox-edge | tr -d '\r' > "$edge_ca"
# By name, never by address: not every TLS stack of a host matches an address in the certificate.
edge() {
  curl -s -o /dev/null -w '%{http_code}' --max-time 40 --cacert "$edge_ca" \
    --resolve player.sandbox.invalid:8085:127.0.0.1 --resolve staff.sandbox.invalid:8085:127.0.0.1 "$@" || :
}
player="Authorization: Bearer synthetic-sandbox-player-token"
events="https://player.sandbox.invalid:8085/player/v1/events?tenantId=00000000-0000-4000-8000-000000000001&bookId=00000000-0000-4000-8000-000000000002"
[ "$(edge "$events")" = "401" ] || fail "the gateway answered an unauthenticated request"
[ "$(edge -H "$player" "$events")" = "200" ] || fail "a player read did not pass the gateway"
[ "$(edge -H "$player" https://player.sandbox.invalid:8085/staff/v1/trading/history)" = "403" ] || fail "a player reached a staff route"
[ "$(edge -H "$player" https://player.sandbox.invalid:8085/internal/v1/stream)" = "404" ] || fail "an unlisted path passed the gateway"
pass "the gateway forwards a listed player read and refuses other audiences and paths"
[ "$(edge https://staff.sandbox.invalid:8085/staff/v1/me/scopes)" = "401" ] || fail "a person route passed without a session"
[ "$(edge -H 'Content-Type: application/json' -d '{}' https://staff.sandbox.invalid:8085/staff/v1/auth/sessions)" = "403" ] ||
  fail "a sign-in without origin and header passed the gateway"
for host in postgres control-postgres catalog-postgres; do
  if compose exec -T api-gateway getent hosts "$host" >/dev/null 2>&1; then
    fail "the gateway resolves $host"
  fi
done
rm -f "$edge_ca"
pass "people meet TLS, origin and session checks, and the gateway reaches no database"
[ "$(edge http://127.0.0.1:8086/v1/realtime)" = "403" ] || fail "the live gateway took a handshake without origin or ticket"
[ "$(edge http://127.0.0.1:8086/internal/v1/stream)" = "401" ] || fail "the live gateway served an unauthenticated path"
pass "the live gateway refuses a handshake without ticket and serves no other path"

out=$(call --header "Authorization: Bearer synthetic-sandbox-player-account-token" \
  --header "Content-Type: application/json" --header "X-Correlation-Id: smoke-correlation-1" \
  --post-data "{$SCOPE,\"playerRef\":\"00000000-0000-4000-8000-000000000004\",\"currency\":\"XTS\"}" \
  http://wallet:8080/internal/v1/wallets)
echo "$out" | grep -q '"available":"0.00"' || fail "wallet open failed: $out"
echo "$out" | grep -qi 'X-Correlation-Id: smoke-correlation-1' || fail "correlation id was not echoed"
pass "authenticated wallet command works and echoes the correlation id"
wallet_id=$(echo "$out" | sed -n 's/.*"walletId":"\([0-9a-f-]*\)".*/\1/p')

OTHER_SCOPE='"tenantId":"00000000-0000-4000-8000-000000000009","bookId":"00000000-0000-4000-8000-000000000002"'
out=$(call --header "Authorization: Bearer synthetic-sandbox-cashier-token" \
  --header "Content-Type: application/json" \
  --post-data "{$OTHER_SCOPE,\"idempotencyKey\":\"smoke-foreign-1\",\"walletId\":\"$wallet_id\",\"amount\":\"1.00\",\"currency\":\"XTS\"}" \
  http://transactions:8080/v1/money/deposits)
echo "$out" | grep -q ' 403' || fail "a credential acted outside its tenant scope: $out"
pass "a credential cannot act outside its configured tenant and book"

out=$(call --header "Authorization: Bearer synthetic-sandbox-cashier-token" \
  --header "Content-Type: application/json" \
  --post-data "{$SCOPE,\"idempotencyKey\":\"smoke-deposit-1\",\"walletId\":\"$wallet_id\",\"amount\":\"1.00\",\"currency\":\"XTS\"}" \
  http://transactions:8080/v1/money/deposits)
echo "$out" | grep -q ' 503' || fail "the shipped artifact accepted a money intent: $out"
pass "shipped transactions artifact fails closed without protection services"

out=$(call --header "Authorization: Bearer synthetic-sandbox-operations-token" \
  --header "Content-Type: application/json" --post-data "{$SCOPE}" \
  http://reconciliation:8080/v1/reconciliation/runs)
echo "$out" | grep -q '"status":"PASSED"' || fail "reconciliation did not pass: $out"
echo "$out" | grep -q '"consistent":1' || fail "reconciliation did not check the wallet: $out"
pass "reconciliation reads the three owners and passes"

out=$(call --header "Content-Type: application/json" --post-data "{}" \
  http://recovery-control:8080/v1/recovery-control/trust-documents)
echo "$out" | grep -q ' 401' || fail "unauthenticated recovery control call was not refused: $out"
# The identity point as both root keys. A small-order key must never be accepted.
WEAK_KEY=MCowBQYDK2VwAyEAAQAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA=
SUBMISSION="{\"document\":\"AAAA\",\"technicalRootKey\":\"$WEAK_KEY\",\"technicalSignature\":\"AAAA\""
SUBMISSION="$SUBMISSION,\"financialRootKey\":\"$WEAK_KEY\",\"financialSignature\":\"AAAA\"}"
out=$(call --header "Authorization: Bearer synthetic-sandbox-trust-operator-token" \
  --header "Content-Type: application/json" --post-data "$SUBMISSION" \
  http://recovery-control:8080/v1/recovery-control/trust-documents)
echo "$out" | grep -q ' 400' || fail "recovery control accepted a small-order root key: $out"
pass "recovery control refuses unauthenticated callers and a small-order key"

# A service asks for its own lease only: another service's credential is refused.
LEASE='{"service":"wallet","challenge":"00000000000000000000000000000000","gateEpoch":0'
LEASE="$LEASE,\"gatePhase\":\"FENCED\",\"watermark\":0}"
out=$(call --header "Authorization: Bearer synthetic-sandbox-recovery-ledger-token" \
  --header "Content-Type: application/json" --post-data "$LEASE" \
  http://recovery-control:8080/v1/recovery-control/leases)
echo "$out" | grep -q ' 403' || fail "recovery control gave a lease to another service: $out"
pass "recovery control gives a lease only to the service that asks for its own"

# Succeeds when the first container can open a TCP connection to the database port of the second.
reaches() { compose exec -T "$1" nc -z -w 3 "$2" 5432 >/dev/null 2>&1; }
# A refusal counts only because the same probe is seen to open a connection.
reaches recovery-control control-postgres || fail "recovery control cannot reach its own cluster"
reaches wallet postgres || fail "the connection probe does not work from a financial service"
for s in wallet ledger transactions reconciliation; do
  if reaches "$s" control-postgres; then fail "$s can reach the control cluster"; fi
done
if reaches recovery-control postgres; then fail "recovery control can reach the financial cluster"; fi
pass "neither cluster is reachable from the services of the other"

out=$(call http://transactions:9090/actuator/health/readiness)
echo "$out" | grep -q '"status":"UP"' || fail "readiness is not UP: $out"
out=$(call http://transactions:9090/actuator/env)
echo "$out" | grep -q ' 404' || fail "unexpected management endpoint exposure: $out"
pass "management port exposes health, not environment"

wait_for() {
  description=$1
  shift
  for _ in $(seq 1 45); do
    if "$@" >/dev/null 2>&1; then pass "$description"; return 0; fi
    sleep 2
  done
  fail "$description"
}
# Every service of the list, counted so that adding one cannot leave it unscraped.
prometheus_targets_up() {
  expected=$(echo "$SERVICES" | wc -w | tr -d ' ')
  compose exec -T prometheus wget -q -O - \
    'http://127.0.0.1:9090/api/v1/query?query=count(up%7Bjob%3D%22ebenyra%22%7D%3D%3D1)' \
    | grep -q "\"$expected\""
}
money_metrics_present() {
  compose exec -T prometheus wget -q -O - \
    'http://127.0.0.1:9090/api/v1/query?query=ebenyra_money_operations_blocked' \
    | grep -q 'ebenyra_money_operations_blocked'
}
traces_present() {
  compose exec -T prometheus wget -q -O - \
    'http://tempo:3200/api/search?tags=service.name%3Dwallet&limit=5' | grep -q '"traceID"'
}
grafana_dashboards() {
  # Runs in the Grafana container so that no host port is required by the gate.
  compose exec -T grafana sh -c \
    'wget -q -O - "http://admin:sandbox-grafana-synthetic@127.0.0.1:3000/api/search?tag=ebenyra"' \
    | grep -q 'ebenyra-global'
}
recovery_metrics_present() {
  compose exec -T prometheus wget -q -O -     'http://127.0.0.1:9090/api/v1/query?query=ebenyra_recovery_epoch' | grep -q 'ebenyra_recovery_epoch'
}
recovery_alerts_loaded() {
  compose exec -T prometheus wget -q -O - 'http://127.0.0.1:9090/api/v1/rules'     | grep -q 'RecoveryFenced' && compose exec -T prometheus wget -q -O - 'http://127.0.0.1:9090/api/v1/rules'     | grep -q 'RecoveryLeaseStale' && compose exec -T prometheus wget -q -O - 'http://127.0.0.1:9090/api/v1/rules'     | grep -q 'RecoveryWatermarkRegression'
}
recovery_panel_provisioned() {
  compose exec -T grafana sh -c     'wget -q -O - "http://admin:sandbox-grafana-synthetic@127.0.0.1:3000/api/dashboards/uid/ebenyra-global"'     | grep -q 'Recovery fence' && compose exec -T grafana sh -c     'wget -q -O - "http://admin:sandbox-grafana-synthetic@127.0.0.1:3000/api/dashboards/uid/ebenyra-global"'     | grep -q 'Recovery watermark regression'
}
wait_for "Prometheus scrapes every service" prometheus_targets_up
wait_for "money recovery metrics are queryable" money_metrics_present
wait_for "traces from a service reach Tempo" traces_present
wait_for "Grafana has the provisioned dashboards" grafana_dashboards
wait_for "the recovery fence metrics are queryable" recovery_metrics_present
wait_for "the recovery fence alerts are loaded" recovery_alerts_loaded
wait_for "the recovery fence panel is provisioned" recovery_panel_provisioned

compose logs wallet 2>/dev/null | grep -q '"ecs"' || fail "logs are not structured"
if compose logs $SERVICES 2>/dev/null | grep -Eq 'synthetic-sandbox-[a-z-]+-token|synthetic-[a-z-]+-(invalidation-token|secret)|-(app|owner)-synthetic'; then
  fail "a credential appears in service logs"
fi
pass "logs are structured and carry no credential"

# Real money rows for the restore drill, written with the sandbox core credential because the
# shipped Transactions artifact refuses new intents.
OPERATION=00000000-0000-4000-8000-00000000000a
EPOCH=$(call --header "Authorization: Bearer synthetic-sandbox-recovery-operator-token" \
  http://recovery-control:8080/v1/recovery-control/state | sed -n 's/.*"epoch":\([0-9]*\).*/\1/p')
[ -n "$EPOCH" ] || fail "the recovery epoch could not be read"
core() {
  call --header "Authorization: Bearer synthetic-sandbox-wallet-ledger-token" \
    --header "Ebenyra-Recovery-Epoch: $EPOCH" --header "Content-Type: application/json" "$@"
}
# An effect command names the epoch of its sender: without it, or with another, it is refused.
out=$(call --header "Authorization: Bearer synthetic-sandbox-wallet-ledger-token" \
  --header "Content-Type: application/json" --post-data "{$SCOPE}" \
  "http://wallet:8080/internal/v1/wallets/$wallet_id/credits")
echo "$out" | grep -q ' 400' || fail "an effect command without the recovery epoch was not refused: $out"
out=$(call --header "Authorization: Bearer synthetic-sandbox-wallet-ledger-token" \
  --header "Ebenyra-Recovery-Epoch: $((EPOCH + 1))" --header "Content-Type: application/json" \
  --post-data "{$SCOPE}" "http://ledger:8080/internal/v1/journals")
echo "$out" | grep -q ' 503' || fail "an effect command of another epoch was not refused: $out"
pass "owner effect commands without or with another recovery epoch are refused"
out=$(core --post-data "{$SCOPE,\"postingKey\":\"smoke-journal\",\"operationId\":\"$OPERATION\",\"currency\":\"XTS\",\"intentHash\":\"5555555555555555555555555555555555555555555555555555555555555555\",\"lines\":[{\"account\":\"SYNTHETIC_FUNDING_CLEARING\",\"accountRef\":\"\",\"side\":\"D\",\"amount\":\"12.34\"},{\"account\":\"PLAYER_CASH_LIABILITY\",\"accountRef\":\"$wallet_id\",\"side\":\"C\",\"amount\":\"12.34\"}]}" \
  http://ledger:8080/internal/v1/journals)
journal_id=$(echo "$out" | sed -n 's/.*"journalId":"\([0-9a-f-]*\)".*/\1/p')
[ -n "$journal_id" ] || fail "could not journal the drill funds: $out"
out=$(core --post-data "{$SCOPE,\"commandKey\":\"smoke-credit\",\"intentHash\":\"5555555555555555555555555555555555555555555555555555555555555555\",\"operationId\":\"$OPERATION\",\"journalId\":\"$journal_id\",\"amount\":\"12.34\",\"currency\":\"XTS\"}" \
  "http://wallet:8080/internal/v1/wallets/$wallet_id/credits")
echo "$out" | grep -q '"status":"APPLIED"' || fail "could not credit the drill funds: $out"

sh scripts/restore-drill.sh ebenyra-smoke
out=$(call --header "Authorization: Bearer synthetic-sandbox-operations-token" \
  --header "Content-Type: application/json" --post-data "{$SCOPE}" \
  http://reconciliation:8080/v1/reconciliation/runs)
echo "$out" | grep -q '"status":"PASSED"' || fail "reconciliation failed after restore: $out"
echo "$out" | grep -q '"consistent":1' || fail "the restored wallet was not checked: $out"
out=$(call --header "Authorization: Bearer synthetic-sandbox-player-account-token" \
  --header "Content-Type: application/json" \
  --post-data "{$SCOPE,\"playerRef\":\"00000000-0000-4000-8000-000000000004\",\"currency\":\"XTS\"}" \
  http://wallet:8080/internal/v1/wallets)
echo "$out" | grep -q '"available":"12.34"' || fail "the restored balance is wrong: $out"
pass "every database restored with identical data and isolation; services and reconciliation pass on it"

# Sports, events and markets: one manual workflow over the shipped images, then the restore of each database.
sh scripts/catalog-smoke.sh ebenyra-smoke
sh scripts/tenancy-smoke.sh ebenyra-smoke
sh scripts/identity-smoke.sh ebenyra-smoke
sh scripts/player-account-smoke.sh ebenyra-smoke
if compose logs $SERVICES 2>/dev/null | grep -Eq 'synthetic-sandbox-[a-z-]+-token|synthetic-[a-z-]+-(invalidation-token|secret)|-(app|owner)-synthetic'; then
  fail "a credential appears in service logs after traffic"
fi
pass "logs carry no credential after the catalog workflow"

# The broker drill over the same images and data (ADR-028).
sh scripts/check-facts-drill.sh ebenyra-smoke || fail "the facts drill failed"

# Check only the final shutdown, not an earlier stop during a restore drill.
for s in $SERVICES; do
  container=$(compose ps --all --quiet "$s")
  [ "$(docker inspect --format '{{.State.Running}}' "$container")" = true ] || fail "$s was not running before SIGTERM"
done
compose stop --timeout 30 $SERVICES >/dev/null 2>&1
for s in $SERVICES; do
  container=$(compose ps --all --quiet "$s")
  code=$(docker inspect --format '{{.State.ExitCode}}' "$container")
  started=$(docker inspect --format '{{.State.StartedAt}}' "$container")
  # 143 is a JVM that finished its shutdown hooks after SIGTERM; 137 would be a forced kill.
  [ "$code" = "143" ] || [ "$code" = "0" ] || fail "$s exited with $code after SIGTERM"
  docker logs --since "$started" "$container" 2>&1 | grep -q 'Graceful shutdown complete' || fail "$s did not drain"
done
pass "services drain and stop on SIGTERM"

# The broker is not part of the sandbox yet; its image is built and held to the same scan.
docker compose build --quiet test-broker
mkdir -p .artifacts/sbom
for s in $SERVICES kafka; do
  docker save --output ".artifacts/$s.tar" "ebenyra/$s:local"
  MSYS_NO_PATHCONV=1 docker run --rm -v "$(pwd -W 2>/dev/null || pwd)/.artifacts:/artifacts" \
    -v ebenyra-trivy-cache:/root/.cache "$TRIVY" image --quiet --input "/artifacts/$s.tar" \
    --format cyclonedx --output "/artifacts/sbom/$s.cdx.json"
  echo "scanning $s"
  MSYS_NO_PATHCONV=1 docker run --rm -v "$(pwd -W 2>/dev/null || pwd)/.artifacts:/artifacts:ro" \
    -v ebenyra-trivy-cache:/root/.cache "$TRIVY" image --quiet --input "/artifacts/$s.tar" \
    --scanners vuln,secret --severity HIGH,CRITICAL --ignore-unfixed --exit-code 1
  rm -f ".artifacts/$s.tar"
done
sh scripts/check-facts-access.sh || fail "the broker access lists are not as declared"
pass "no fixable HIGH or CRITICAL finding; SBOMs written to .artifacts/sbom"
echo "Image gate passed."
