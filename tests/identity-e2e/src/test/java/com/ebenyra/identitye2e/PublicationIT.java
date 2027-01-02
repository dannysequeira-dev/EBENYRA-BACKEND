package com.ebenyra.identitye2e;

import static com.ebenyra.identitye2e.RaceIT.decision;
import static com.ebenyra.identitye2e.RaceIT.inOrder;
import static com.ebenyra.identitye2e.TenancyStack.ORGANIZER;
import static com.ebenyra.identitye2e.TenancyStack.READER;
import static com.ebenyra.identitye2e.TenancyStack.accepted;
import static com.ebenyra.identitye2e.TenancyStack.body;
import static com.ebenyra.identitye2e.TenancyStack.ok;
import static com.ebenyra.identitye2e.TenancyStack.refused;
import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Supplier;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;

/** Publications against what changes the set of affected books, against each other, and the past they leave. */
class PublicationIT {

    private static TenancyStack stack;

    @BeforeAll
    static void start() {
        stack = TenancyStack.shared();
    }

    /** Far enough that it is never effective during the tests, and can be withdrawn. */
    private static Instant later() {
        return Instant.now().plus(Duration.ofDays(2)).truncatedTo(ChronoUnit.MICROS);
    }

    private record Version(String bundle, UUID tenant, int number, Instant from) {
        TenancyStack.Response submit() {
            return accepted(stack.submit(bundle, tenant, number, from));
        }

        Supplier<TenancyStack.Response> withdrawal() {
            var command = body(tenant);
            return () -> stack.post(ORGANIZER, "/policies/" + bundle + "/versions/" + number + "/withdrawal", command);
        }
    }

    private static Version version(String bundle, UUID tenant, Map<String, String> values, Instant from) {
        var created = ok(stack.post(ORGANIZER, "/policies/" + bundle + "/versions", body(tenant, "values", values)));
        return new Version(bundle, tenant, Integer.parseInt(created.text("number")), from);
    }

    private static List<String> schedule(UUID book) {
        JsonNode record =
                ok(stack.get(READER, "/directory/books/" + book)).body().get("record");
        List<String> instants = new ArrayList<>();
        for (int i = 0; record.has("schedule." + i + ".from"); i++) {
            instants.add(record.get("schedule." + i + ".from").asString());
        }
        return instants;
    }

    private static void both(
            boolean publicationFirst, TenancyStack.Response publication, Supplier<TenancyStack.Response> other) {
        var results = publicationFirst ? inOrder(decision(publication), other) : inOrder(other, decision(publication));
        ok(results.first());
        ok(results.second());
    }

    @Test
    void aBookCreatedDuringAPublicationCarriesItInBothOrders() {
        for (boolean publicationFirst : new boolean[] {true, false}) {
            UUID operator = UUID.randomUUID();
            var group = stack.organization(operator, 0);
            UUID tenant = group.get(0).tenant();
            var version = version("TENANT:" + tenant, tenant, Map.of("presentation.theme", "x"), later());
            var publication = version.submit();
            var command = body(tenant, "bookId", group.get(1).book(), "name", "New");

            both(publicationFirst, publication, () -> stack.post(ORGANIZER, "/books", command));

            assertThat(schedule(group.get(1).book()))
                    .as("publication first: " + publicationFirst)
                    .contains(version.from().toString());

            // The withdrawal takes the same lock.
            var third = body(tenant, "bookId", group.get(2).book(), "name", "Third");
            Supplier<TenancyStack.Response> creation = () -> stack.post(ORGANIZER, "/books", third);
            var results = publicationFirst
                    ? inOrder(version.withdrawal(), creation)
                    : inOrder(creation, version.withdrawal());
            ok(results.first());
            ok(results.second());
            assertThat(schedule(group.get(2).book())).isEmpty();
            assertThat(schedule(group.get(1).book())).isEmpty();
        }
    }

    @Test
    void aJurisdictionBindingDuringAPublicationCarriesItInBothOrders() {
        Map<String, String> values =
                Map.of("protection.kyc-policy-ref", "kyc-ar-1", "protection.protection-policy-ref", "rg-ar-1");
        for (boolean publicationFirst : new boolean[] {true, false}) {
            var org = stack.org();
            var version = version("JURISDICTION:AR", null, values, later());
            var publication = version.submit();
            var binding = accepted(org.requestJurisdiction("AR"));

            both(publicationFirst, publication, decision(binding));

            assertThat(schedule(org.book))
                    .as("publication first: " + publicationFirst)
                    .contains(version.from().toString());
            ok(version.withdrawal().get());
        }
    }

    @Test
    void anOperatorChangeDuringAPublicationCarriesItInBothOrders() {
        for (boolean publicationFirst : new boolean[] {true, false}) {
            var org = stack.org();
            UUID second = UUID.randomUUID();
            ok(stack.post(ORGANIZER, "/operators", body(org.tenant, "operatorId", second, "name", "Second")));
            var version = version("OPERATOR:" + second, org.tenant, Map.of("presentation.theme", "x"), later());
            var publication = version.submit();
            var change = accepted(org.requestOperator(second));

            both(publicationFirst, publication, decision(change));

            assertThat(schedule(org.book))
                    .as("publication first: " + publicationFirst)
                    .contains(version.from().toString());
        }
    }

    @Test
    void twoPublicationsOfOneInstantLeaveOneAndTwoLevelsBothCount() {
        var org = stack.org();
        String bundle = "BOOK:" + org.book;
        Instant from = later();
        var one = version(bundle, org.tenant, Map.of("presentation.theme", "one"), from)
                .submit();
        var two = version(bundle, org.tenant, Map.of("presentation.theme", "two"), from)
                .submit();

        var results = inOrder(decision(one), decision(two));
        ok(results.first());
        refused(results.second(), 409, "EFFECTIVE_TIME_TAKEN");

        var tenant =
                version("TENANT:" + org.tenant, org.tenant, Map.of("presentation.locale", "es"), from.plusSeconds(1));
        var book = version(bundle, org.tenant, Map.of("presentation.theme", "three"), from.plusSeconds(2));
        var both = inOrder(decision(tenant.submit()), decision(book.submit()));
        ok(both.first());
        ok(both.second());
        assertThat(schedule(org.book))
                .containsExactly(
                        from.toString(), tenant.from().toString(), book.from().toString());
    }

    @Test
    void thePolicyOfAPastInstantIsReproducedWithItsDigest() {
        var org = stack.org().active();
        String bundle = "BOOK:" + org.book;
        Instant first = Instant.now().plusSeconds(18).truncatedTo(ChronoUnit.MICROS);
        Instant second = first.plusSeconds(3);
        var one = version(bundle, org.tenant, Map.of("session.max-idle-minutes", "10"), first);
        var two = version(bundle, org.tenant, Map.of("session.max-idle-minutes", "5"), second);
        stack.approve(one.submit());
        stack.approve(two.submit());
        String before = effective(org, null).toString();
        TenancyStack.waitUntil(first);
        JsonNode live = effective(org, null);
        refused(stack.get(ORGANIZER, path(org) + "&at=" + Instant.now().minusSeconds(1)), 409, "INSTANT_NOT_SETTLED");

        TenancyStack.waitUntil(second.plusSeconds(6));

        JsonNode past = effective(org, first.plusSeconds(1));
        assertThat(past.get("values")).isEqualTo(live.get("values"));
        assertThat(past.get("digest").asString()).isEqualTo(live.get("digest").asString());
        assertThat(past.get("values").get("session.max-idle-minutes").asString())
                .isEqualTo("10");
        assertThat(effective(org, first.minusSeconds(8)).toString()).isEqualTo(before);
        assertThat(effective(org, null)
                        .get("values")
                        .get("session.max-idle-minutes")
                        .asString())
                .isEqualTo("5");
    }

    private static String path(TenancyStack.Org org) {
        return "/policies/effective?tenantId=" + org.tenant + "&bookId=" + org.book;
    }

    private static JsonNode effective(TenancyStack.Org org, Instant at) {
        return ok(stack.get(ORGANIZER, path(org) + (at == null ? "" : "&at=" + at)))
                .body();
    }
}
