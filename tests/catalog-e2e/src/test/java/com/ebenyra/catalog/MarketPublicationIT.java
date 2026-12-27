package com.ebenyra.catalog;

import static com.ebenyra.catalog.CatalogStack.OPERATIONS;
import static com.ebenyra.catalog.CatalogStack.get;
import static com.ebenyra.catalog.CatalogStack.ok;
import static com.ebenyra.catalog.CatalogStack.post;
import static com.ebenyra.catalog.CatalogStack.sha;
import static org.assertj.core.api.Assertions.assertThat;

import com.ebenyra.marketpublication.MarketPublicationApplication;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.context.ConfigurableApplicationContext;

/** S14 board commands against the real event owner. */
class MarketPublicationIT {

    static final String WITHOUT_ORM = "--spring.autoconfigure.exclude="
            + "org.springframework.boot.hibernate.autoconfigure.HibernateJpaAutoConfiguration,"
            + "org.springframework.boot.data.jpa.autoconfigure.DataJpaRepositoriesAutoConfiguration";

    private static CatalogStack stack;
    private static ConfigurableApplicationContext publication;
    private static UUID event;

    @BeforeAll
    static void start() {
        stack = new CatalogStack();
        String code = "B" + UUID.randomUUID().toString().substring(0, 8).toUpperCase(Locale.ROOT);
        var events = new EventFixtures(stack);
        event = new MarketFixtures(stack).game(events, events.sport(code), code).event();
        publication = publication(CatalogStack.url(stack.events));
    }

    private static ConfigurableApplicationContext publication(String eventsUrl, String... extra) {
        String scopes = stack.tenant + "/" + stack.book;
        String[] base = CatalogStack.arguments(
                "market_publication",
                WITHOUT_ORM,
                "--EBENYRA_CALLER_OPERATIONS_SHA256=" + sha(OPERATIONS),
                "--EBENYRA_CALLER_TRADING_OPERATIONS_SHA256=" + sha("synthetic-trading-invalidation-token"),
                "--EBENYRA_CALLER_TRADING_OPERATIONS_SCOPES=" + stack.tenant + "/" + stack.book,
                "--EBENYRA_CALLER_PROBABILITY_MODEL_SHA256=" + sha("synthetic-model-invalidation-token"),
                "--EBENYRA_CALLER_PROBABILITY_MODEL_SCOPES=" + stack.tenant + "/" + stack.book,
                "--EBENYRA_CALLER_SPORTS_FEED_ADAPTER_SHA256=" + sha("synthetic-feed-invalidation-token"),
                "--EBENYRA_CALLER_SPORTS_FEED_ADAPTER_SCOPES=" + stack.tenant + "/" + stack.book,
                "--EBENYRA_CALLER_PRICING_ENGINE_SHA256=" + sha("synthetic-pricing-invalidation-token"),
                "--EBENYRA_CALLER_PRICING_ENGINE_SCOPES=" + stack.tenant + "/" + stack.book,
                "--EBENYRA_CALLER_EXPERIENCE_SHA256=" + sha(ExperienceView.BOARD_TOKEN),
                "--EBENYRA_CALLER_EXPERIENCE_SCOPES=" + stack.tenant + "/" + stack.book,
                "--EBENYRA_CALLER_OPERATIONS_SCOPES=" + scopes,
                "--EBENYRA_EVENTS_URL=" + eventsUrl,
                "--EBENYRA_EVENTS_TOKEN=synthetic-publication-token",
                // Publication is proved with real prices in PricingEngineIT.
                "--EBENYRA_PRICING_URL=http://127.0.0.1:1",
                "--EBENYRA_PRICING_TOKEN=synthetic-publication-token",
                "--EBENYRA_MARKETS_URL=" + CatalogStack.url(stack.markets),
                "--EBENYRA_MARKETS_TOKEN=synthetic-publication-token");
        return MarketPublicationApplication.builder()
                .run(java.util.stream.Stream.concat(java.util.Arrays.stream(base), java.util.Arrays.stream(extra))
                        .toArray(String[]::new));
    }

    @AfterAll
    static void stop() {
        publication.close();
        stack.close();
    }

    private static Map<String, Object> command(String intent, Integer expected) {
        Map<String, Object> command = stack.command("intent", intent);
        if (expected != null) {
            command.put("expectedRevision", expected);
        }
        return command;
    }

    private static CatalogStack.Response set(ConfigurableApplicationContext at, UUID id, Map<String, Object> command) {
        return post(at, OPERATIONS, "/internal/v1/board/events/" + id, command);
    }

    private static tools.jackson.databind.JsonNode view(UUID id) {
        return ok(get(publication, OPERATIONS, "/internal/v1/board/events/" + id + stack.scopeQuery()))
                .body();
    }

    @Test
    void anEventIsOffByDefaultPutOnAtTheSeenRevisionAndTakenOffWithoutItsOwner() {
        assertThat(view(event).get("visibility").asString()).isEqualTo("NONE");

        var on = command("ON_BOARD", 0);
        var receipt = ok(set(publication, event, on)).body();
        assertThat(receipt.get("revision").asInt()).isEqualTo(1);
        assertThat(ok(set(publication, event, on)).body()).isEqualTo(receipt);
        assertThat(view(event).get("visibility").asString()).isEqualTo("SCHEDULE");
        assertThat(set(publication, event, command("ON_BOARD", 0)).code()).isEqualTo("REVISION_CONFLICT");
        var altered = new LinkedHashMap<>(on);
        altered.put("reason", "another reason");
        assertThat(set(publication, event, altered).status()).isEqualTo(409);

        try (var cut = publication("http://127.0.0.1:1")) {
            assertThat(set(cut, event, command("ON_BOARD", 1)).status()).isEqualTo(503);
            ok(set(cut, event, command("OFF_BOARD", null)));
        }
        assertThat(view(event).get("visibility").asString()).isEqualTo("NONE");
        assertThat(view(event).get("revision").asInt()).isEqualTo(2);
        assertThat(CatalogStack.count(
                        "market_publication",
                        "SELECT count(*) FROM outbox_event WHERE tenant_id = ? AND payload ->> 'eventId' = ?"
                                + " AND event_type = 'EventBoardChanged'",
                        stack.tenant,
                        event.toString()))
                .isEqualTo(2);
    }

    @Test
    void aCancellationReachesTheBoardThroughTheBrokerWithoutAnyCommand() {
        String broker = System.getenv("EBENYRA_TEST_BROKER");
        assertThat(broker).as("the gate runs a broker").isNotNull();
        String code = "C" + UUID.randomUUID().toString().substring(0, 8).toUpperCase(Locale.ROOT);
        var events = new EventFixtures(stack);
        UUID cancelled =
                new MarketFixtures(stack).game(events, events.sport(code), code).event();
        String bootstrap = "--ebenyra.broker.bootstrap=" + broker;
        try (var relaying =
                        stack.startEvents(CatalogStack.url(stack.catalog), bootstrap, "--ebenyra.broker.relay=true");
                var consuming = publication(CatalogStack.url(relaying), bootstrap)) {
            var put = ok(set(consuming, cancelled, command("ON_BOARD", 0))).body();
            assertThat(put.get("revision").asInt()).isEqualTo(1);
            int revision = ok(get(relaying, OPERATIONS, "/internal/v1/events/" + cancelled + stack.scopeQuery()))
                    .body()
                    .get("revision")
                    .asInt();
            ok(post(
                    relaying,
                    OPERATIONS,
                    "/internal/v1/events/" + cancelled + "/status",
                    stack.command("expectedRevision", revision, "status", "CANCELLED")));

            org.awaitility.Awaitility.await()
                    .atMost(java.time.Duration.ofSeconds(60))
                    .untilAsserted(() -> assertThat(
                                    view(cancelled).get("sportingStatus").asString())
                            .isEqualTo("CANCELLED"));
            assertThat(view(cancelled).get("visibility").asString()).isEqualTo("NONE");

            // The same version stated differently ends the authority and keeps the event off.
            UUID contradicted = new MarketFixtures(stack)
                    .game(events, events.sport(code + "X"), code + "X")
                    .event();
            ok(set(consuming, contradicted, command("ON_BOARD", 0)));
            var facts = consuming.getBean(com.ebenyra.marketpublication.application.OwnerFactService.class);
            facts.eventStated(statement(contradicted, "{\"n\":1}"), contradicted, "SCHEDULED", 9);
            facts.eventStated(statement(contradicted, "{\"n\":2}"), contradicted, "SCHEDULED", 9);
            assertThat(view(contradicted).get("visibility").asString()).isEqualTo("NONE");
            int seen = view(contradicted).get("revision").asInt();
            assertThat(set(consuming, contradicted, command("ON_BOARD", seen)).code())
                    .isEqualTo("EVENT_QUARANTINED");
        }
    }

    private static com.ebenyra.marketpublication.domain.Delivery statement(UUID id, String payload) {
        return new com.ebenyra.marketpublication.domain.Delivery(
                UUID.randomUUID(), "event-lifecycle", "EventSuspended", 1, "Event", id, 9, stack.tenant, null, payload);
    }

    @Test
    void authorityIsRenewedWhileTheOwnerStatesTheEventAndIsNeverRevived() throws Exception {
        String code = "R" + UUID.randomUUID().toString().substring(0, 8).toUpperCase(Locale.ROOT);
        var events = new EventFixtures(stack);
        UUID renewed =
                new MarketFixtures(stack).game(events, events.sport(code), code).event();
        String renewals = "SELECT count(*) FROM outbox_event WHERE tenant_id = ? AND payload ->> 'eventId' = ?"
                + " AND event_type = 'EventBoardAuthorityRenewed'";
        try (var brief = publication(
                CatalogStack.url(stack.events),
                "--EBENYRA_MAX_AUTHORITY_AGE=4s",
                "--ebenyra.publication.sweep-delay=200ms")) {
            ok(set(brief, renewed, command("ON_BOARD", 0)));
            // Well past the age of the first statement it is still offered, at the same revision.
            Thread.sleep(6_000);
            var seen = ok(get(brief, OPERATIONS, "/internal/v1/board/events/" + renewed + stack.scopeQuery()))
                    .body();
            assertThat(seen.get("visibility").asString()).isEqualTo("SCHEDULE");
            assertThat(seen.get("revision").asInt()).isEqualTo(1);
            assertThat(CatalogStack.count("market_publication", renewals, stack.tenant, renewed.toString()))
                    .isGreaterThanOrEqualTo(1);

            try (var connection = CatalogStack.connect("market_publication", "owner");
                    var lapse = connection.prepareStatement(
                            "UPDATE event_board SET observed_at = now() - interval '1 hour' WHERE event_id = ?")) {
                lapse.setObject(1, renewed);
                lapse.executeUpdate();
            }
            long before = CatalogStack.count("market_publication", renewals, stack.tenant, renewed.toString());
            Thread.sleep(1_500);
            assertThat(ok(get(brief, OPERATIONS, "/internal/v1/board/events/" + renewed + stack.scopeQuery()))
                            .body()
                            .get("visibility")
                            .asString())
                    .isEqualTo("NONE");
            assertThat(CatalogStack.count("market_publication", renewals, stack.tenant, renewed.toString()))
                    .isEqualTo(before);
            // A refused command does not bring lapsed authority back; putting it on at the seen revision does.
            assertThat(set(brief, renewed, command("ON_BOARD", 0)).code()).isEqualTo("REVISION_CONFLICT");
            assertThat(ok(get(brief, OPERATIONS, "/internal/v1/board/events/" + renewed + stack.scopeQuery()))
                            .body()
                            .get("visibility")
                            .asString())
                    .isEqualTo("NONE");
            ok(set(brief, renewed, command("ON_BOARD", 1)));
            assertThat(ok(get(brief, OPERATIONS, "/internal/v1/board/events/" + renewed + stack.scopeQuery()))
                            .body()
                            .get("visibility")
                            .asString())
                    .isEqualTo("SCHEDULE");
        }
    }

    @Test
    void theBoardReachesTheExperienceViewThroughTheBrokerAndLeavesItWhenTakenOff() {
        String broker = System.getenv("EBENYRA_TEST_BROKER");
        assertThat(broker).as("the gate runs a broker").isNotNull();
        String code = "X" + UUID.randomUUID().toString().substring(0, 8).toUpperCase(Locale.ROOT);
        var events = new EventFixtures(stack);
        UUID shown =
                new MarketFixtures(stack).game(events, events.sport(code), code).event();
        String bootstrap = "--ebenyra.broker.bootstrap=" + broker;
        try (var relaying = publication(CatalogStack.url(stack.events), bootstrap, "--ebenyra.broker.relay=true");
                var experience =
                        ExperienceView.start(stack, bootstrap, "--EBENYRA_BOARD_URL=" + CatalogStack.url(relaying))) {
            ok(set(relaying, shown, command("ON_BOARD", 0)));
            org.awaitility.Awaitility.await()
                    .atMost(java.time.Duration.ofSeconds(60))
                    .untilAsserted(() -> {
                        var response = get(experience, ExperienceView.PLAYER, "/v1/events" + stack.scopeQuery());
                        assertThat(response.status()).as(viewState()).isEqualTo(200);
                        assertThat(response.body().toString()).as(viewState()).contains(shown.toString());
                    });
            assertThat(ok(ExperienceView.markets(experience, stack, shown))
                            .body()
                            .get("data")
                            .size())
                    .isZero();
            assertThat(get(
                                    experience,
                                    ExperienceView.PLAYER,
                                    "/v1/events?tenantId=" + stack.tenant + "&bookId=" + UUID.randomUUID())
                            .status())
                    .isEqualTo(403);

            ok(set(relaying, shown, command("OFF_BOARD", null)));
            org.awaitility.Awaitility.await()
                    .atMost(java.time.Duration.ofSeconds(60))
                    .untilAsserted(() ->
                            assertThat(ExperienceView.events(experience, stack)).doesNotContain(shown.toString()));
            assertThat(ExperienceView.markets(experience, stack, shown).status())
                    .isEqualTo(404);
        }
    }

    @Test
    void aWithdrawalThatArrivesDuringTheFirstCommandIsNotOverwritten() throws Exception {
        String code = "W" + UUID.randomUUID().toString().substring(0, 8).toUpperCase(Locale.ROOT);
        var events = new EventFixtures(stack);
        UUID raced =
                new MarketFixtures(stack).game(events, events.sport(code), code).event();
        var facts = publication.getBean(com.ebenyra.marketpublication.application.OwnerFactService.class);
        var transaction = publication.getBean(com.ebenyra.common.application.ports.UnitOfWork.class);
        var applied = new java.util.concurrent.CountDownLatch(1);
        var commit = new java.util.concurrent.CountDownLatch(1);
        try (var threads = java.util.concurrent.Executors.newFixedThreadPool(2)) {
            // The cancellation is applied while the event has no board, and commits only after the command waits on it.
            var fact = threads.submit(() -> transaction.run(() -> {
                facts.eventStated(statement(raced, "{\"n\":1}"), raced, "CANCELLED", 9);
                applied.countDown();
                try {
                    commit.await();
                } catch (InterruptedException interrupted) {
                    throw new IllegalStateException(interrupted);
                }
            }));
            applied.await();
            var command = threads.submit(() -> set(publication, raced, command("ON_BOARD", 0)));
            Thread.sleep(1_000);
            assertThat(command.isDone()).isFalse();
            commit.countDown();
            fact.get();
            assertThat(command.get().code()).isEqualTo("OWNER_CHANGED");
        }
        assertThat(view(raced).get("visibility").asString()).isEqualTo("NONE");
        // A later command whose read is still older than the fact is refused as well.
        assertThat(set(publication, raced, command("ON_BOARD", 0)).code()).isEqualTo("OWNER_CHANGED");
    }

    @Test
    void theViewIsBuiltAgainFromTheBoardSnapshotAndStaysClosedUntilItIs() {
        String code = "S" + UUID.randomUUID().toString().substring(0, 8).toUpperCase(Locale.ROOT);
        var events = new EventFixtures(stack);
        UUID shown =
                new MarketFixtures(stack).game(events, events.sport(code), code).event();
        ok(set(publication, shown, command("ON_BOARD", 0)));
        String rebuild = "/internal/v1/projection/rebuild";
        try (var cut = ExperienceView.start(stack)) {
            // The owner cannot be read: the rebuild fails and nothing is shown, not even what was held before.
            assertThat(post(cut, ExperienceView.OPERATOR, rebuild, Map.of()).status())
                    .isEqualTo(503);
            assertThat(get(cut, ExperienceView.PLAYER, "/v1/events" + stack.scopeQuery())
                            .code())
                    .isEqualTo("PROJECTION_REBUILDING");
        }
        try (var experience = ExperienceView.start(stack, "--EBENYRA_BOARD_URL=" + CatalogStack.url(publication))) {
            assertThat(post(experience, ExperienceView.PLAYER, rebuild, Map.of())
                            .status())
                    .isEqualTo(403);
            ok(post(experience, ExperienceView.OPERATOR, rebuild, Map.of()));
            // Listed again once its card has been read again.
            until(() -> ExperienceView.events(experience, stack).contains(shown.toString()));

            // An operator of one book cannot close the view of another one; it stays open.
            try (var wider = ExperienceView.start(
                    stack,
                    "--EBENYRA_BOARD_URL=" + CatalogStack.url(publication),
                    "--ebenyra.experience.scopes=" + stack.tenant + "/" + stack.book + "," + UUID.randomUUID() + "/"
                            + UUID.randomUUID())) {
                assertThat(post(wider, ExperienceView.OPERATOR, rebuild, Map.of())
                                .status())
                        .isEqualTo(403);
                assertThat(ExperienceView.events(wider, stack)).contains(shown.toString());
            }

            // Without any fact, the next rebuild learns that the event left the board.
            ok(set(publication, shown, command("OFF_BOARD", null)));
            ok(post(experience, ExperienceView.OPERATOR, rebuild, Map.of()));
            assertThat(ExperienceView.events(experience, stack)).doesNotContain(shown.toString());
        }
    }

    @Test
    void aConsumerWhoseFactsWereDroppedRebuildsInsteadOfSkippingAhead() throws Exception {
        String broker = System.getenv("EBENYRA_TEST_BROKER");
        assertThat(broker).as("the gate runs a broker").isNotNull();
        String code = "R" + UUID.randomUUID().toString().substring(0, 8).toUpperCase(Locale.ROOT);
        var events = new EventFixtures(stack);
        UUID shown =
                new MarketFixtures(stack).game(events, events.sport(code), code).event();
        String bootstrap = "--ebenyra.broker.bootstrap=" + broker;
        String topic = "ebenyra.facts.market-publication.v1";
        try (var relaying = publication(CatalogStack.url(stack.events), bootstrap, "--ebenyra.broker.relay=true")) {
            String board = "--EBENYRA_BOARD_URL=" + CatalogStack.url(relaying);
            try (var experience = ExperienceView.start(stack, bootstrap, board)) {
                ok(set(relaying, shown, command("ON_BOARD", 0)));
                until(() -> {
                    // Not yet readable while it recovers at its first start.
                    var response = get(experience, ExperienceView.PLAYER, "/v1/events" + stack.scopeQuery());
                    return response.status() == 200
                            && response.body().toString().contains(shown.toString());
                });
            }
            // The event is taken off while the consumer is down, and the log loses that fact before it returns.
            ok(set(relaying, shown, command("OFF_BOARD", null)));
            until(() -> CatalogStack.count(
                            "market_publication",
                            "SELECT count(*) FROM outbox_event o WHERE NOT EXISTS"
                                    + " (SELECT 1 FROM outbox_delivery d WHERE d.event_id = o.event_id)"
                                    + " AND NOT EXISTS (SELECT 1 FROM outbox_exclusion x WHERE x.event_id = o.event_id)")
                    == 0);
            dropAll(broker, topic);
            try (var experience = ExperienceView.start(stack, bootstrap, board)) {
                until(() -> {
                    var response = get(experience, ExperienceView.PLAYER, "/v1/events" + stack.scopeQuery());
                    return response.status() == 200
                            && !response.body().toString().contains(shown.toString());
                });
                // A position that lies beyond the end of the log is not continued from either.
                try (var connection = CatalogStack.connect("experience_query", "app");
                        var statement = connection.createStatement()) {
                    statement.executeUpdate("UPDATE consumer_position SET next_offset = 1000000000");
                }
            }
            try (var experience = ExperienceView.start(stack, bootstrap, board)) {
                until(() -> CatalogStack.count(
                                        "experience_query",
                                        "SELECT count(*) FROM consumer_position WHERE next_offset >= 1000000000")
                                == 0
                        && CatalogStack.count("experience_query", "SELECT count(*) FROM consumer_position") > 0);
                // The recovered view opens once the consumer has caught up, and never shows what was taken off.
                until(() -> get(experience, ExperienceView.PLAYER, "/v1/events" + stack.scopeQuery())
                                .status()
                        == 200);
                assertThat(ExperienceView.events(experience, stack)).doesNotContain(shown.toString());
            }
        }
    }

    private static void until(java.util.concurrent.Callable<Boolean> condition) {
        org.awaitility.Awaitility.await()
                .atMost(java.time.Duration.ofSeconds(60))
                .pollInterval(java.time.Duration.ofMillis(250))
                .until(condition);
    }

    /** What retention does when a consumer stays away too long. */
    private static void dropAll(String broker, String topic) throws Exception {
        try (var admin =
                org.apache.kafka.clients.admin.Admin.create(Map.<String, Object>of("bootstrap.servers", broker))) {
            var partitions = admin.describeTopics(java.util.List.of(topic))
                    .allTopicNames()
                    .get()
                    .get(topic)
                    .partitions();
            for (var info : partitions) {
                var partition = new org.apache.kafka.common.TopicPartition(topic, info.partition());
                long end = admin.listOffsets(Map.of(partition, org.apache.kafka.clients.admin.OffsetSpec.latest()))
                        .partitionResult(partition)
                        .get()
                        .offset();
                admin.deleteRecords(Map.of(partition, org.apache.kafka.clients.admin.RecordsToDelete.beforeOffset(end)))
                        .all()
                        .get();
            }
        }
    }

    @Test
    void aRunningConsumerNoticesThatTheTopicChangedUnderIt() throws Exception {
        String broker = System.getenv("EBENYRA_TEST_BROKER");
        assertThat(broker).as("the gate runs a broker").isNotNull();
        String topic = "ebenyra.facts.market-publication.v1";
        String bootstrap = "--ebenyra.broker.bootstrap=" + broker;
        try (var admin = org.apache.kafka.clients.admin.Admin.create(
                        Map.<String, Object>of("bootstrap.servers", broker));
                var experience = ExperienceView.start(
                        stack, bootstrap, "--EBENYRA_BOARD_URL=" + CatalogStack.url(publication))) {
            // The topic exists once another test or this one has published to it.
            try {
                admin.createTopics(java.util.List.of(new org.apache.kafka.clients.admin.NewTopic(topic, 1, (short) 1)))
                        .all()
                        .get();
            } catch (java.util.concurrent.ExecutionException exists) {
                assertThat(exists).hasCauseInstanceOf(org.apache.kafka.common.errors.TopicExistsException.class);
            }
            int before = partitions(admin, topic);
            assertThat(experience.isRunning()).isTrue();
            until(() -> positionsHeld() == before);
            admin.createPartitions(Map.of(topic, org.apache.kafka.clients.admin.NewPartitions.increaseTo(before + 1)))
                    .all()
                    .get();
            until(() -> positionsHeld() == before + 1);
        }
    }

    private static int partitions(org.apache.kafka.clients.admin.Admin admin, String topic) {
        try {
            return admin.describeTopics(java.util.List.of(topic))
                    .allTopicNames()
                    .get()
                    .get(topic)
                    .partitions()
                    .size();
        } catch (InterruptedException | java.util.concurrent.ExecutionException failed) {
            throw new IllegalStateException(failed);
        }
    }

    private static long positionsHeld() {
        return CatalogStack.count("experience_query", "SELECT count(*) FROM consumer_position");
    }

    @Test
    void recoveryTakesAuthorityFromABoardWhoseOwnerCannotBeRead() {
        String code = "U" + UUID.randomUUID().toString().substring(0, 8).toUpperCase(Locale.ROOT);
        var events = new EventFixtures(stack);
        UUID shown =
                new MarketFixtures(stack).game(events, events.sport(code), code).event();
        ok(set(publication, shown, command("ON_BOARD", 0)));
        String unread = "SELECT count(*) FROM event_board_change WHERE reason = 'OWNER_UNREAD_AFTER_GAP'"
                + " AND event_id = '" + shown + "'";
        try (var cut = publication("http://127.0.0.1:1")) {
            cut.getBean(com.ebenyra.marketpublication.application.AuthorityService.class)
                    .reconcile();
        }
        assertThat(CatalogStack.count("market_publication", unread)).isOne();
    }

    @Test
    void aRecoveredViewStaysClosedUntilItsConsumerHasCaughtUp() throws Exception {
        String view = "/v1/events" + stack.scopeQuery();
        try (var experience = ExperienceView.start(stack, "--EBENYRA_BOARD_URL=" + CatalogStack.url(publication))) {
            var listener = new com.ebenyra.experiencequery.adapter.in.messaging.BoardFactListener(
                    experience.getBean(com.ebenyra.experiencequery.application.ProjectionService.class),
                    experience.getBean(com.ebenyra.experiencequery.application.RebuildService.class));
            listener.recover();
            assertThat(get(experience, ExperienceView.PLAYER, view).status()).isEqualTo(503);
            assertThat(listener.whole()).isFalse();
            listener.caughtUp();
            assertThat(get(experience, ExperienceView.PLAYER, view).status()).isEqualTo(200);
        }
    }

    @Test
    void anOperatorRebuildLeavesTheViewClosedWhileNoFactCanBeRead() throws Exception {
        String view = "/v1/events" + stack.scopeQuery();
        try (var experience = ExperienceView.start(
                stack,
                "--ebenyra.broker.bootstrap=localhost:1",
                "--EBENYRA_BOARD_URL=" + CatalogStack.url(publication))) {
            rebuild(experience);
            assertThat(get(experience, ExperienceView.PLAYER, view).status()).isEqualTo(503);
        }
        // Left open for the other tests, by the path that has no facts to wait for.
        try (var experience = ExperienceView.start(stack, "--EBENYRA_BOARD_URL=" + CatalogStack.url(publication))) {
            rebuild(experience);
            assertThat(get(experience, ExperienceView.PLAYER, view).status()).isEqualTo(200);
        }
    }

    @Test
    void aRecordThatCannotBeAppliedBlocksItsEventAndOneThatCannotBeReadBlocksTheView() throws Exception {
        String broker = System.getenv("EBENYRA_TEST_BROKER");
        assertThat(broker).as("the gate runs a broker").isNotNull();
        String code = "Q" + UUID.randomUUID().toString().substring(0, 8).toUpperCase(Locale.ROOT);
        var events = new EventFixtures(stack);
        UUID shown =
                new MarketFixtures(stack).game(events, events.sport(code), code).event();
        ok(set(publication, shown, command("ON_BOARD", 0)));
        String bootstrap = "--ebenyra.broker.bootstrap=" + broker;
        String view = "/v1/events" + stack.scopeQuery();
        try (var experience =
                ExperienceView.start(stack, bootstrap, "--EBENYRA_BOARD_URL=" + CatalogStack.url(publication))) {
            // The rebuild reads the board from its owner; then the consumer takes its position.
            rebuild(experience);
            until(() -> {
                var response = get(experience, ExperienceView.PLAYER, view);
                return positionsHeld() > 0
                        && response.status() == 200
                        && response.body().toString().contains(shown.toString());
            });
            var aggregate = UUID.randomUUID();
            var fact = new java.util.LinkedHashMap<String, Object>();
            fact.put("eventId", UUID.randomUUID());
            fact.put("producer", "market-publication");
            fact.put("eventType", "EventBoardChanged");
            fact.put("schemaVersion", 99);
            fact.put("aggregateType", "EventBoard");
            fact.put("aggregateId", aggregate);
            fact.put("aggregateVersion", 1);
            fact.put("tenantId", stack.tenant);
            fact.put("bookId", stack.book);
            fact.put("payload", Map.of("eventId", shown));
            send(broker, new tools.jackson.databind.json.JsonMapper().writeValueAsString(fact));
            // Retried a bounded number of times, then the event it names is hidden and consumption goes on.
            until(() -> {
                var response = get(experience, ExperienceView.PLAYER, view);
                return response.status() == 200 && !response.body().toString().contains(shown.toString());
            });
            assertThat(quarantined("EVENT")).isPositive();

            // An event id that is none blocks the view, and a NUL in the record does not stop its being kept.
            fact.put("eventId", UUID.randomUUID());
            fact.put("payload", Map.of("eventId", "x\u0000"));
            send(broker, new tools.jackson.databind.json.JsonMapper().writeValueAsString(fact) + "\u0000");
            until(() -> get(experience, ExperienceView.PLAYER, view).status() == 503);
            assertThat(quarantined("CONSUMER")).isPositive();
        }
        // The block is stored: a restart does not end it.
        try (var experience =
                ExperienceView.start(stack, bootstrap, "--EBENYRA_BOARD_URL=" + CatalogStack.url(publication))) {
            assertThat(get(experience, ExperienceView.PLAYER, view).status()).isEqualTo(503);

            // Only an operator rebuild releases it, and reading then goes on behind the bad record.
            rebuild(experience);
            until(() -> {
                var response = get(experience, ExperienceView.PLAYER, view);
                return response.status() == 200 && response.body().toString().contains(shown.toString());
            });

            // A rebuild that did not finish is finished by the listener, although it holds a position.
            try (var connection = CatalogStack.connect("experience_query", "app");
                    var statement = connection.createStatement()) {
                statement.executeUpdate("UPDATE projection_state SET phase = 'REBUILDING'");
            }
            until(() -> get(experience, ExperienceView.PLAYER, view).status() == 200);
        }

        // Shutting down leaves the view as it was.
        try (var experience = ExperienceView.start(stack)) {
            assertThat(get(experience, ExperienceView.PLAYER, view).status()).isEqualTo(200);
        }

        // Releasing S14 takes a credential for every book with a board.
        try (var other = publication(
                CatalogStack.url(stack.events),
                "--ebenyra.auth.callers.operations.scopes=" + UUID.randomUUID() + "/" + UUID.randomUUID())) {
            assertThat(post(other, OPERATIONS, "/internal/v1/board/reconcile", Map.of())
                            .status())
                    .isEqualTo(403);
        }
        assertThat(post(publication, OPERATIONS, "/internal/v1/board/reconcile", Map.of())
                        .status())
                .isEqualTo(202);
    }

    // The listener may be recovering at the same moment; then the later of the two rebuilds finishes the work.
    private static void rebuild(ConfigurableApplicationContext experience) {
        assertThat(post(experience, ExperienceView.OPERATOR, "/internal/v1/projection/rebuild", Map.of())
                        .status())
                .isIn(200, 409);
    }

    private static String viewState() {
        var phases = new StringBuilder("view");
        for (String phase : java.util.List.of("ACTIVE", "REBUILDING", "BLOCKED")) {
            phases.append(' ')
                    .append(phase)
                    .append('=')
                    .append(CatalogStack.count(
                            "experience_query", "SELECT count(*) FROM projection_state WHERE phase = '" + phase + "'"));
        }
        return phases
                + " generation=" + CatalogStack.count("experience_query", "SELECT generation FROM projection_state")
                + " positions=" + positionsHeld()
                + " next="
                + CatalogStack.count("experience_query", "SELECT coalesce(max(next_offset), -1) FROM consumer_position")
                + " quarantined=" + CatalogStack.count("experience_query", "SELECT count(*) FROM fact_quarantine");
    }

    private static long quarantined(String scope) {
        return CatalogStack.count(
                "experience_query", "SELECT count(*) FROM fact_quarantine WHERE scope = '" + scope + "'");
    }

    private static void send(String broker, String value) throws Exception {
        var text = org.apache.kafka.common.serialization.StringSerializer.class.getName();
        try (var producer = new org.apache.kafka.clients.producer.KafkaProducer<String, String>(
                Map.of("bootstrap.servers", broker, "key.serializer", text, "value.serializer", text))) {
            producer.send(new org.apache.kafka.clients.producer.ProducerRecord<>(
                            "ebenyra.facts.market-publication.v1", "test", value))
                    .get();
        }
    }

    @Test
    void anUnknownEventAndAnotherBookAreRefused() {
        // Evidence of an earlier projection generation does not keep a rebuilt one closed.
        String code = "G" + UUID.randomUUID().toString().substring(0, 8).toUpperCase(Locale.ROOT);
        var events = new EventFixtures(stack);
        UUID rebuilt =
                new MarketFixtures(stack).game(events, events.sport(code), code).event();
        try (var connection = CatalogStack.connect("market_publication", "owner");
                var insert = connection.prepareStatement(
                        "INSERT INTO inbox_conflict (consumer, event_id, content_hash,"
                                + " producer, aggregate_id, fact_slot, aggregate_version, content) VALUES"
                                + " ('market-publication-board/0', gen_random_uuid(), 'h', 'event-lifecycle', ?, 's', 1, 'c')")) {
            insert.setObject(1, rebuilt);
            insert.executeUpdate();
        } catch (java.sql.SQLException failed) {
            throw new IllegalStateException(failed);
        }
        ok(set(publication, rebuilt, command("ON_BOARD", 0)));
        assertThat(set(publication, UUID.randomUUID(), command("ON_BOARD", 0)).status())
                .isEqualTo(404);
        // The snapshot pages the boards of the scope in event order and only of it.
        String snapshot = "/internal/v1/board/snapshot" + stack.scopeQuery();
        var first = ok(get(publication, OPERATIONS, snapshot + "&limit=1")).body();
        assertThat(first.get("events").size()).isEqualTo(1);
        var rest = ok(get(
                        publication,
                        OPERATIONS,
                        snapshot + "&limit=50&after=" + first.get("next").asString()))
                .body();
        assertThat(rest.get("events")
                        .valueStream()
                        .map(seen -> seen.get("eventId").asString()))
                .doesNotContain(first.get("events").get(0).get("eventId").asString());
        assertThat(get(publication, OPERATIONS, snapshot + "&limit=51").status())
                .isEqualTo(400);
        assertThat(get(
                                publication,
                                OPERATIONS,
                                "/internal/v1/board/snapshot?tenantId=" + stack.tenant + "&bookId=" + UUID.randomUUID())
                        .status())
                .isEqualTo(403);
        var foreign = new LinkedHashMap<>(command("OFF_BOARD", null));
        foreign.put("bookId", UUID.randomUUID());
        assertThat(set(publication, event, foreign).status()).isEqualTo(403);
    }
}
