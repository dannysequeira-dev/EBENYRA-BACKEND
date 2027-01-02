package com.ebenyra.identitye2e;

import static com.ebenyra.identitye2e.TenancyStack.APPROVER;
import static com.ebenyra.identitye2e.TenancyStack.ORGANIZER;
import static com.ebenyra.identitye2e.TenancyStack.READER;
import static com.ebenyra.identitye2e.TenancyStack.accepted;
import static com.ebenyra.identitye2e.TenancyStack.body;
import static com.ebenyra.identitye2e.TenancyStack.count;
import static com.ebenyra.identitye2e.TenancyStack.ok;
import static com.ebenyra.identitye2e.TenancyStack.refused;
import static org.assertj.core.api.Assertions.assertThat;

import com.ebenyra.tenancypolicy.domain.Canonical;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.function.Supplier;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;

/**
 * The deployment filled to its limits (100 books of one tenant, 500 in all): protective commands, publication,
 * withdrawal and reseed within the transaction bound, their query counts and plans, and the directory in pages.
 */
class LimitsIT {

    private static final Duration BOUND = Duration.ofSeconds(5);

    private static TenancyStack stack;
    private static final List<TenancyStack.Org> FULL = new ArrayList<>();
    private static TenancyStack.Org small;
    private static TenancyStack.Pair spare;
    private static final List<String> REPORT = new ArrayList<>();

    @BeforeAll
    static void fill() {
        stack = TenancyStack.shared();
        small = stack.org().active();
        // A tenant without any book, made while there is room, to meet the total limit with.
        spare = TenancyStack.pair();
        ok(stack.post(ORGANIZER, "/tenants", body(null, "tenantId", spare.tenant(), "name", "Spare")));
        for (int i = 0; i < 4; i++) {
            FULL.add(stack.org().active());
        }
        FULL.forEach(org -> copies(org, 99));
        while (count("SELECT count(*) FROM book") < 500) {
            var filler = stack.org().active();
            copies(filler, (int) Math.min(99, 500 - count("SELECT count(*) FROM book")));
        }
        TenancyStack.asOwner("ANALYZE");
    }

    @AfterAll
    static void empty() throws IOException {
        String bulk = "(SELECT id FROM book WHERE name = 'bulk')";
        List<String> statements = new ArrayList<>();
        for (String table :
                new String[] {"operator_assignment", "jurisdiction_binding", "book_product", "book_fence", "book"}) {
            statements.add("ALTER TABLE " + table + " DISABLE TRIGGER USER");
            statements.add(
                    "DELETE FROM " + table + " WHERE " + (table.equals("book") ? "id" : "book_id") + " IN " + bulk);
            statements.add("ALTER TABLE " + table + " ENABLE TRIGGER USER");
        }
        TenancyStack.asOwner(statements.toArray(String[]::new));
        Files.write(Path.of("target", "limits-report.txt"), REPORT);
        REPORT.forEach(System.out::println);
    }

    /** Active books like the first one of the organization, written as the owner: the API takes too long for 500. */
    private static void copies(TenancyStack.Org org, int count) {
        String ids = "(SELECT id FROM book WHERE tenant_id = '" + org.tenant + "' AND name = 'bulk')";
        String from = " FROM book WHERE id IN " + ids;
        TenancyStack.asOwner(
                "INSERT INTO book (id, tenant_id, name, state, version, realm_id, first_activated_at, "
                        + "confirmed_epoch) SELECT md5('bulk' || n || tenant_id)::uuid, tenant_id, 'bulk', state, "
                        + "version, realm_id, first_activated_at, confirmed_epoch FROM book, generate_series(1, "
                        + count + ") n WHERE id = '" + org.book + "'",
                "INSERT INTO book_fence (book_id, tenant_id, epoch, version, state) SELECT b.id, b.tenant_id, "
                        + "f.epoch, f.version, f.state FROM book b JOIN book_fence f ON f.book_id = '" + org.book
                        + "' WHERE b.id IN " + ids,
                "INSERT INTO operator_assignment (id, tenant_id, book_id, operator_id, valid_from, recorded_by) "
                        + "SELECT gen_random_uuid(), tenant_id, id, '" + org.operator + "', now(), 'bulk'" + from,
                "INSERT INTO jurisdiction_binding (id, tenant_id, book_id, jurisdiction, valid_from, recorded_by) "
                        + "SELECT gen_random_uuid(), tenant_id, id, 'AR', now(), 'bulk'" + from,
                "INSERT INTO book_product (tenant_id, book_id, product, declared) "
                        + "SELECT tenant_id, id, 'sportsbook', true" + from);
    }

    private static Duration timed(String what, Supplier<TenancyStack.Response> command) {
        long started = System.nanoTime();
        TenancyStack.Response response = command.get();
        Duration taken = Duration.ofNanos(System.nanoTime() - started);
        ok(response);
        REPORT.add(what + ": " + taken.toMillis() + " ms");
        assertThat(taken).as(what).isLessThan(BOUND);
        return taken;
    }

    private static long blocked(TenancyStack.Org org) {
        return count("SELECT count(*) FROM book_fence WHERE tenant_id = ? AND state = 'BLOCKED'", org.tenant);
    }

    private static List<String> statements(Supplier<TenancyStack.Response> command) {
        Stubs.SQL.clear();
        Stubs.recording = true;
        try {
            ok(command.get());
        } finally {
            Stubs.recording = false;
        }
        return List.copyOf(Stubs.SQL);
    }

    @Test
    void theLimitsHoldAndEveryRewriteFitsTheTransactionBound() {
        REPORT.add("books in all: " + count("SELECT count(*) FROM book") + ", largest tenant: 100");

        var first = FULL.get(0);
        String state = TenancyStack.state();
        refused(
                stack.post(ORGANIZER, "/books", body(first.tenant, "bookId", first.book, "name", "x")),
                409,
                "BOOK_LIMIT");
        // The limit of the deployment binds a tenant that has no book at all.
        assertThat(count("SELECT count(*) FROM book")).isEqualTo(500);
        refused(
                stack.post(ORGANIZER, "/books", body(spare.tenant(), "bookId", spare.book(), "name", "x")),
                409,
                "BOOK_LIMIT");
        assertThat(TenancyStack.state()).isEqualTo(state);

        List<String> ofHundred = statements(() -> {
            var response = first.tenantState("SUSPENDED");
            return response;
        });
        assertThat(blocked(first)).isEqualTo(100);
        List<String> ofOne = statements(() -> small.tenantState("SUSPENDED"));
        assertThat(ofHundred).as("statements do not grow with the books").hasSameSizeAs(ofOne);
        REPORT.add("statements of a tenant suspension, 1 book and 100 books: " + ofOne.size() + " and "
                + ofHundred.size());
        explain(ofHundred);

        var second = FULL.get(1);
        timed("tenant suspension, 100 books", () -> second.tenantState("SUSPENDED"));
        assertThat(blocked(second)).isEqualTo(100);

        var third = FULL.get(2);
        timed(
                "operator suspension, 100 books",
                () -> stack.post(
                        ORGANIZER,
                        "/operators/" + third.operator + "/state",
                        body(third.tenant, "state", "SUSPENDED", "expectedVersion", 1)));
        assertThat(blocked(third)).isEqualTo(100);

        var publication = platformPublication();
        List<String> publishing = new ArrayList<>();
        timed("platform publication, 500 books", () -> {
            Stubs.SQL.clear();
            Stubs.recording = true;
            try {
                return stack.decide(APPROVER, publication.requested(), "APPROVE");
            } finally {
                Stubs.recording = false;
                publishing.addAll(Stubs.SQL);
            }
        });
        REPORT.add("statements of a publication over 500 books: " + publishing.size());
        timed("withdrawal, 500 books", publication.withdrawal());

        var fourth = FULL.get(3);
        var during = platformPublication();
        CompletableFuture<Duration> publishingNow = CompletableFuture.supplyAsync(() -> timed(
                "publication, 500 books, with a suspension at the same time",
                () -> stack.decide(APPROVER, during.requested(), "APPROVE")));
        CompletableFuture<Duration> suspending = CompletableFuture.supplyAsync(() ->
                timed("tenant suspension, 100 books, during a publication", () -> fourth.tenantState("SUSPENDED")));
        publishingNow.join();
        suspending.join();
        assertThat(blocked(fourth)).isEqualTo(100);

        // The publication holds the head of the directory while the suspension arrives.
        var behind = platformPublication();
        CompletableFuture<TenancyStack.Response> held;
        CompletableFuture<Duration> waiting;
        try (var _ = new TenancyStack.Held("LOCK TABLE audit_record IN EXCLUSIVE MODE")) {
            held = CompletableFuture.supplyAsync(() -> stack.decide(APPROVER, behind.requested(), "APPROVE"));
            TenancyStack.awaitBlocked(1);
            waiting = CompletableFuture.supplyAsync(
                    () -> timed("suspension of a book that waits behind a publication", () -> fourth.suspend()));
            TenancyStack.awaitBlocked(2);
        }
        ok(held.join());
        waiting.join();
        ok(during.withdrawal().get());
        ok(behind.withdrawal().get());

        pages();

        long epoch = count("SELECT epoch FROM security_epoch");
        TenancyStack.asOwner("UPDATE security_epoch SET epoch = " + (epoch + 1));
        long started = System.nanoTime();
        ok(stack.get(READER, "/directory"));
        REPORT.add("opening of an epoch with 500 books (bound 120 s): "
                + Duration.ofNanos(System.nanoTime() - started).toMillis() + " ms");
        assertThat(count("SELECT count(*) FROM book_fence WHERE epoch = ? AND state = 'OPEN'", epoch + 1))
                .isZero();
    }

    private record Publication(TenancyStack.Response requested, Supplier<TenancyStack.Response> withdrawal) {}

    /** The baseline values again, two days ahead: they change nothing and every book is rewritten. */
    private static Publication platformPublication() {
        Map<String, String> values = new LinkedHashMap<>();
        values.put("auth.sign-in-methods", "google,local");
        values.put("auth.player-mfa-required", "false");
        values.put("auth.step-up-required", "false");
        values.put("auth.minimum-assurance", "AAL1");
        values.put("session.max-idle-minutes", "30");
        values.put("session.max-absolute-minutes", "720");
        values.put("access.public-browsing", "true");
        values.put("access.player-registration", "true");
        values.put("product.sportsbook.available", "true");
        String path = "/policies/PLATFORM/versions";
        int number = Integer.parseInt(
                ok(stack.post(ORGANIZER, path, body(null, "values", values))).text("number"));
        var requested = accepted(stack.submit(
                "PLATFORM", null, number, Instant.now().plus(Duration.ofDays(2)).truncatedTo(ChronoUnit.MICROS)));
        var command = body(null);
        return new Publication(requested, () -> stack.post(ORGANIZER, path + "/" + number + "/withdrawal", command));
    }

    /** More than one page, up to a number that the reader fixed, with commits in between. */
    private static void pages() {
        JsonNode head = ok(stack.get(READER, "/directory")).body();
        long epoch = head.get("epoch").asLong();
        long until = head.get("watermark").asLong();
        assertThat(until).isGreaterThan(1000);
        long after = until - 250;
        String digest = ok(stack.get(READER, "/directory/chain?epoch=" + epoch + "&number=" + after))
                .text("digest");
        int pages = 0;
        while (after < until) {
            JsonNode page = ok(stack.get(READER, "/directory?epoch=" + epoch + "&after=" + after + "&until=" + until))
                    .body();
            assertThat(page.get("watermark").asLong()).isEqualTo(until);
            assertThat(page.get("changes").size()).isBetween(1, 100);
            for (JsonNode change : page.get("changes")) {
                Map<String, String> record = new LinkedHashMap<>();
                change.get("record")
                        .properties()
                        .forEach(field ->
                                record.put(field.getKey(), field.getValue().asString()));
                assertThat(change.get("position").asLong()).isEqualTo(after + 1);
                after = change.get("position").asLong();
                digest = Canonical.chain(
                        digest,
                        epoch,
                        after,
                        change.get("recordType").asString(),
                        change.get("recordId").asString(),
                        record);
                assertThat(change.get("digest").asString()).isEqualTo(digest);
            }
            if (pages++ == 0) {
                // The read is interrupted by a commit; it goes on where it was.
                ok(small.suspend());
            }
        }
        assertThat(pages).isEqualTo(3);
        assertThat(after).isEqualTo(until);
        assertThat(ok(stack.get(READER, "/directory")).body().get("watermark").asLong())
                .isGreaterThan(until);
    }

    /** The plans of the distinct statements, as the runtime role under row-level security. */
    private static void explain(List<String> statements) {
        List<String> plans = new ArrayList<>();
        try (Connection connection = java.sql.DriverManager.getConnection(
                        TenancyStack.jdbcUrl() + "?preferQueryMode=simple",
                        "tenancy_policy_app",
                        "tenancy_policy-app-synthetic");
                Statement statement = connection.createStatement()) {
            statement.execute("SET ebenyra.tenant = 'platform'");
            for (String sql : new LinkedHashSet<>(statements)) {
                plans.add("");
                plans.add(sql.strip());
                try (ResultSet rows = statement.executeQuery("EXPLAIN (GENERIC_PLAN, COSTS OFF) " + numbered(sql))) {
                    while (rows.next()) {
                        plans.add("    " + rows.getString(1));
                    }
                } catch (SQLException e) {
                    plans.add("    not explained: "
                            + e.getMessage().lines().findFirst().orElse(""));
                }
            }
            Files.write(Path.of("target", "query-plans.txt"), plans);
        } catch (SQLException | IOException e) {
            throw new IllegalStateException(e);
        }
    }

    private static String numbered(String sql) {
        StringBuilder out = new StringBuilder();
        int number = 0;
        for (char c : sql.toCharArray()) {
            if (c == '?') {
                out.append('$').append(++number);
            } else {
                out.append(c);
            }
        }
        return out.toString();
    }
}
