package com.ebenyra.identitye2e;

import static com.ebenyra.identitye2e.TenancyStack.READER;
import static com.ebenyra.identitye2e.TenancyStack.body;
import static com.ebenyra.identitye2e.TenancyStack.count;
import static com.ebenyra.identitye2e.TenancyStack.ok;
import static com.ebenyra.identitye2e.TenancyStack.refused;
import static org.assertj.core.api.Assertions.assertThat;

import com.ebenyra.tenancypolicy.domain.Canonical;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;

/** The chained directory: paging, commit order and verification by a reader (A-DIR-01, F012-06). */
class DirectoryIT {

    private static TenancyStack stack;

    @BeforeAll
    static void start() {
        stack = TenancyStack.shared();
    }

    private static JsonNode page(long epoch, long after) {
        return ok(stack.get(READER, "/directory?epoch=" + epoch + "&after=" + after))
                .body();
    }

    @Test
    void aReaderRebuildsTheChainFromItsOrigin() {
        stack.org().active();
        long epoch = ok(stack.get(READER, "/directory")).body().get("epoch").asLong();
        long after = 0;
        String digest = Canonical.origin(epoch);
        JsonNode page;
        do {
            page = page(epoch, after);
            assertThat(page.get("afterDigest").asString()).isEqualTo(digest);
            assertThat(page.get("changes").size()).isLessThanOrEqualTo(100);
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
            assertThat(page.get("nextAfter").asLong()).isEqualTo(after);
        } while (after < page.get("watermark").asLong());
        assertThat(page.get("watermarkDigest").asString()).isEqualTo(digest);

        var link = ok(stack.get(READER, "/directory/chain?epoch=" + epoch + "&number=" + after));
        assertThat(link.text("digest")).isEqualTo(digest);
        refused(
                stack.get(READER, "/directory/chain?epoch=" + epoch + "&number=" + (after + 1000)),
                404,
                "UNKNOWN_NUMBER");
        refused(stack.get(READER, "/directory?epoch=" + (epoch + 7) + "&after=1"), 409, "POSITION_EXPIRED");
    }

    @Test
    void nothingAppearsBehindAWatermarkThatAReaderAlreadyHas() {
        UUID first = TenancyStack.pair().tenant();
        UUID second = TenancyStack.pair().tenant();
        var head = ok(stack.get(READER, "/directory")).body();
        long epoch = head.get("epoch").asLong();
        long watermark = head.get("watermark").asLong();

        CompletableFuture<TenancyStack.Response> one;
        CompletableFuture<TenancyStack.Response> two;
        // The audit record is the last write: the first command waits with its directory record uncommitted.
        try (var _ = new TenancyStack.Held("LOCK TABLE audit_record IN EXCLUSIVE MODE")) {
            one = CompletableFuture.supplyAsync(() ->
                    stack.post(TenancyStack.ORGANIZER, "/tenants", body(null, "tenantId", first, "name", "Late")));
            TenancyStack.awaitBlocked(1);
            two = CompletableFuture.supplyAsync(() ->
                    stack.post(TenancyStack.ORGANIZER, "/tenants", body(null, "tenantId", second, "name", "Later")));
            TenancyStack.awaitBlocked(2);
            assertThat(page(epoch, watermark).get("watermark").asLong()).isEqualTo(watermark);
        }
        ok(one.join());
        ok(two.join());

        var changes = page(epoch, watermark).get("changes");
        assertThat(changes.size()).isEqualTo(2);
        assertThat(changes.get(0).get("recordId").asString()).isEqualTo(first.toString());
        assertThat(changes.get(0).get("position").asLong()).isEqualTo(watermark + 1);
        assertThat(changes.get(1).get("recordId").asString()).isEqualTo(second.toString());
        assertThat(changes.get(1).get("position").asLong()).isEqualTo(watermark + 2);
        assertThat(count("SELECT count(*) FROM directory_change WHERE epoch = ?", epoch))
                .isEqualTo(count("SELECT max(position) FROM directory_change WHERE epoch = ?", epoch));
    }

    @Test
    void theDirectoryAndTheFencesAreSeparatePermissions() {
        // A context of a person opens no route of a workload.
        refused(stack.get(TenancyStack.ORGANIZER, "/directory"), 401, "UNAUTHENTICATED");
        refused(
                stack.get(TenancyStack.APPROVER, "/fences?book=" + UUID.randomUUID() + "/" + UUID.randomUUID()),
                401,
                "UNAUTHENTICATED");
        var outside = TenancyStack.outside();
        refused(stack.get(READER, "/fences?book=" + outside.tenant() + "/" + outside.book()), 404, "NOT_FOUND");
    }
}
