#!/bin/sh
# Proves the access lists of the sandbox broker (ADR-028): what a service is granted works and the rest is refused.
# It starts only the broker and the declaration of topics, in a project of its own, and removes both.
set -eu
cd "$(dirname "$0")/.."
export MSYS_NO_PATHCONV=1
compose() { docker compose -p ebenyra-facts-check -f deploy/compose.sandbox.yaml -f deploy/compose.facts.yaml "$@"; }
trap 'compose down --volumes --remove-orphans >/dev/null 2>&1 || :' EXIT
fail() { echo "FAIL - $1" >&2; exit 1; }

compose up --detach --build fact-broker >/dev/null 2>&1 || fail "the broker did not start"
compose run --rm -T fact-topics >/dev/null 2>&1 || fail "the topics and grants were not declared"

# The grants are exactly these, so that a missing one and an extra one both fail.
listed=$(compose run --rm -T --no-deps --entrypoint sh fact-topics -ec '
  printf "%s\n" security.protocol=SASL_PLAINTEXT sasl.mechanism=PLAIN \
    "sasl.jaas.config=org.apache.kafka.common.security.plain.PlainLoginModule required username=\"admin\" password=\"synthetic-facts-admin-secret\";" \
    > /tmp/admin.properties
  /opt/kafka/bin/kafka-acls.sh --bootstrap-server fact-broker:9092 --command-config /tmp/admin.properties --list' 2>/dev/null \
  | awk '/ResourcePattern/ { split($0, a, /resourceType=|, name=|, patternType=|\)/); resource = a[2] " " a[3] " " a[4] }
         /principal=/ { split($0, p, /principal=User:|, host=|, operation=|, permissionType=|\)/)
                        print resource, p[2], p[4], p[5] }' | LC_ALL=C sort)
expected=$({
  for owner in event-lifecycle market-catalog pricing-engine market-publication; do
    echo "$owner $owner WRITE"
  done
  for owner in event-lifecycle market-catalog pricing-engine; do echo "$owner market-publication READ"; done
  echo "market-publication experience-query READ"
} | while read -r owner principal operation; do
  for granted_operation in "$operation" DESCRIBE; do
    echo "TOPIC ebenyra.facts.$owner.v1 LITERAL $principal $granted_operation ALLOW"
  done
done | LC_ALL=C sort)
[ "$listed" = "$expected" ] || fail "the grants are not the declared ones: $listed"
echo "ok - the grants are exactly the declared ones"

# probe <principal> <secret> <produce|consume> <producer of the topic>; prints what the client said.
probe() {
  compose run --rm -T --no-deps --entrypoint sh fact-topics -ec '
    printf "%s\n" security.protocol=SASL_PLAINTEXT sasl.mechanism=PLAIN max.block.ms=10000 \
      "sasl.jaas.config=org.apache.kafka.common.security.plain.PlainLoginModule required username=\"$1\" password=\"$2\";" \
      > /tmp/client.properties
    topic="ebenyra.facts.$4.v1"
    if [ "$3" = produce ]; then
      echo probe | timeout 40 /opt/kafka/bin/kafka-console-producer.sh --bootstrap-server fact-broker:9092 \
        --producer.config /tmp/client.properties --topic "$topic" 2>&1 || :
    else
      for partition in 0 1 2; do
        timeout 40 /opt/kafka/bin/kafka-console-consumer.sh --bootstrap-server fact-broker:9092 \
          --consumer.config /tmp/client.properties --topic "$topic" --partition "$partition" --offset earliest \
          --max-messages 1 --timeout-ms 8000 2>&1 || :
      done
    fi' probe "$1" "$2" "$3" "$4" 2>&1
}
secret() { echo "synthetic-facts-$1-secret"; }
refused() { printf '%s' "$1" | grep -qE "$2" || fail "$3: $(printf '%s' "$1" | tail -3)"; echo "ok - $3"; }
granted() {
  if printf '%s' "$1" | grep -qE "AuthorizationException|AuthenticationException|Authentication failed|ERROR"; then
    fail "$2: $(printf '%s' "$1" | tail -3)"
  fi
  echo "ok - $2"
}

out=$(probe pricing-engine "$(secret pricing-engine)" produce pricing-engine)
granted "$out" "a producer writes its own topic"
out=$(probe pricing-engine "$(secret pricing-engine)" produce event-lifecycle)
refused "$out" "TopicAuthorizationException|Not authorized" "a producer cannot write another owner's topic"
out=$(probe market-publication "$(secret market-publication)" consume pricing-engine)
printf '%s\n' "$out" | grep -qx probe || fail "a consumer reads a topic it consumes: $(printf '%s' "$out" | tail -3)"
printf '%s' "$out" | grep -qE "AuthorizationException|Authentication failed" && fail "a consumer was refused"
echo "ok - a consumer reads a topic it consumes"
out=$(probe experience-query "$(secret experience-query)" consume pricing-engine)
refused "$out" "TopicAuthorizationException|Not authorized" "a consumer cannot read a topic it does not consume"
out=$(probe experience-query "$(secret experience-query)" produce market-publication)
refused "$out" "TopicAuthorizationException|ClusterAuthorizationException|Not authorized" "a consumer cannot write"
out=$(probe pricing-engine wrong-secret produce pricing-engine)
refused "$out" "Authentication failed|SaslAuthenticationException" "a wrong secret is refused"

echo "Facts access check passed."
