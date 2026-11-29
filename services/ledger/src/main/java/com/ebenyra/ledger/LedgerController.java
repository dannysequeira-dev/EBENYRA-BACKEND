package com.ebenyra.ledger;

import com.ebenyra.money.CurrencyUnit;
import com.ebenyra.platform.ApiException;
import com.ebenyra.platform.Caller;
import java.util.List;
import java.util.UUID;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestAttribute;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** Internal API. Only workload callers reach it; it is never exposed through public ingress. */
@RestController
@RequestMapping("/internal/v1")
public class LedgerController {

    private final LedgerService ledger;

    public LedgerController(LedgerService ledger) {
        this.ledger = ledger;
    }

    public record PostRequest(
            UUID tenantId, UUID bookId, String postingKey, UUID operationId, String currency, List<Line> lines) {

        public PostRequest {
            lines = lines == null ? List.of() : List.copyOf(lines);
        }
    }

    public record ReversalRequest(UUID tenantId, UUID bookId, String postingKey, UUID operationId) {}

    public record Position(UUID walletId, String currency, String balance) {}

    @PostMapping("/journals")
    public JournalView post(@RequestAttribute(Caller.ATTRIBUTE) Caller caller, @RequestBody PostRequest request) {
        caller.require("ledger:post");
        return ledger.post(
                caller.scope(request.tenantId(), request.bookId()),
                request.postingKey(),
                required(request.operationId()),
                CurrencyUnit.of(request.currency()),
                request.lines());
    }

    @PostMapping("/journals/{journalId}/reversal")
    public JournalView reverse(
            @RequestAttribute(Caller.ATTRIBUTE) Caller caller,
            @PathVariable UUID journalId,
            @RequestBody ReversalRequest request) {
        caller.require("ledger:post");
        return ledger.reverse(
                caller.scope(request.tenantId(), request.bookId()),
                journalId,
                request.postingKey(),
                required(request.operationId()));
    }

    @GetMapping("/journals/{journalId}")
    public JournalView get(
            @RequestAttribute(Caller.ATTRIBUTE) Caller caller,
            @PathVariable UUID journalId,
            @RequestParam UUID tenantId,
            @RequestParam UUID bookId) {
        caller.require("ledger:read");
        return ledger.get(caller.scope(tenantId, bookId), journalId);
    }

    @GetMapping("/positions/player-cash/{walletId}")
    public Position position(
            @RequestAttribute(Caller.ATTRIBUTE) Caller caller,
            @PathVariable UUID walletId,
            @RequestParam UUID tenantId,
            @RequestParam UUID bookId,
            @RequestParam String currency) {
        caller.require("ledger:read");
        CurrencyUnit unit = CurrencyUnit.of(currency);
        return new Position(
                walletId, unit.code(), ledger.playerCashPosition(caller.scope(tenantId, bookId), walletId, unit));
    }

    /** {@code nextAfter} is absent on the last page. */
    public record WalletJournals(List<WalletJournal> journals, UUID nextAfter) {
        public WalletJournals {
            journals = List.copyOf(journals);
        }
    }

    public record PlayerCashReferences(List<PlayerCashReference> references) {
        public PlayerCashReferences {
            references = List.copyOf(references);
        }
    }

    @GetMapping("/positions/player-cash")
    public PlayerCashReferences references(
            @RequestAttribute(Caller.ATTRIBUTE) Caller caller,
            @RequestParam UUID tenantId,
            @RequestParam UUID bookId,
            @RequestParam(defaultValue = "") String afterRef,
            @RequestParam(defaultValue = "") String afterCurrency,
            @RequestParam(defaultValue = "500") int limit) {
        caller.require("ledger:read");
        return new PlayerCashReferences(
                ledger.playerCashReferences(caller.scope(tenantId, bookId), afterRef, afterCurrency, page(limit)));
    }

    @GetMapping("/positions/player-cash/{walletId}/journals")
    public WalletJournals journals(
            @RequestAttribute(Caller.ATTRIBUTE) Caller caller,
            @PathVariable UUID walletId,
            @RequestParam UUID tenantId,
            @RequestParam UUID bookId,
            @RequestParam String currency,
            @RequestParam(required = false) UUID after,
            @RequestParam(required = false) Integer limit) {
        caller.require("ledger:read");
        // Without a limit the answer is complete. A client that does not follow pages must never
        // mistake a truncated history for drift.
        int size = limit == null ? UNPAGED : page(limit);
        List<WalletJournal> found = ledger.playerCashJournals(
                caller.scope(tenantId, bookId), walletId, CurrencyUnit.of(currency), after, size + 1);
        UUID next = found.size() > size ? found.get(size - 1).journalId() : null;
        return new WalletJournals(found.stream().limit(size).toList(), next);
    }

    /** Leaves room for the one extra row that detects a further page. */
    private static final int UNPAGED = Integer.MAX_VALUE - 1;

    private static int page(int limit) {
        if (limit < 1 || limit > 1000) {
            throw ApiException.invalid("INVALID_REQUEST", "The limit must be between 1 and 1000");
        }
        return limit;
    }

    private static UUID required(UUID value) {
        if (value == null) {
            throw ApiException.invalid("INVALID_REQUEST", "A required identifier is missing");
        }
        return value;
    }
}
