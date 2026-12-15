package com.ebenyra.ledger.application.rest.controllers;

import com.ebenyra.common.domain.exceptions.Problem;
import com.ebenyra.common.domain.money.CurrencyUnit;
import com.ebenyra.infrastructure.platform.Caller;
import com.ebenyra.ledger.domain.service.dto.command.IntentDeclaration;
import com.ebenyra.ledger.domain.service.dto.command.PostingLine;
import com.ebenyra.ledger.domain.service.dto.response.JournalFactView;
import com.ebenyra.ledger.domain.service.dto.response.JournalView;
import com.ebenyra.ledger.domain.service.dto.response.OwnerReceipt;
import com.ebenyra.ledger.domain.service.dto.response.PlayerCashReferenceView;
import com.ebenyra.ledger.domain.service.dto.response.WalletJournals;
import com.ebenyra.ledger.domain.service.policies.LedgerPermissions;
import com.ebenyra.ledger.domain.service.ports.input.service.JournalCommandService;
import com.ebenyra.ledger.domain.service.ports.input.service.LedgerQueryService;
import java.util.List;
import java.util.UUID;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestAttribute;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** Internal API. Only workload callers reach it; it is never exposed through public ingress. */
@RestController
@RequestMapping("/internal/v1")
public class LedgerController {

    private final JournalCommandService commands;
    private final LedgerQueryService queries;

    public LedgerController(JournalCommandService commands, LedgerQueryService queries) {
        this.commands = commands;
        this.queries = queries;
    }

    public record PostRequest(
            UUID tenantId,
            UUID bookId,
            String postingKey,
            UUID operationId,
            String currency,
            List<PostingLine> lines,
            String intentHash,
            UUID reservationId) {

        public PostRequest {
            lines = lines == null ? List.of() : List.copyOf(lines);
        }
    }

    public record ReversalRequest(UUID tenantId, UUID bookId, String postingKey, UUID operationId, String intentHash) {}

    public record Position(UUID walletId, String currency, String balance) {}

    @PostMapping("/journals")
    public JournalView post(
            @RequestAttribute(Caller.ATTRIBUTE) Caller caller,
            @RequestHeader(name = MODE_HEADER, required = false) String mode,
            @RequestBody PostRequest request) {
        caller.require(LedgerPermissions.POST);
        return commands.post(
                caller.scope(request.tenantId(), request.bookId()),
                request.postingKey(),
                required(request.operationId()),
                CurrencyUnit.of(request.currency()),
                request.lines(),
                new IntentDeclaration(request.intentHash(), request.reservationId()),
                reassertion(mode));
    }

    @PostMapping("/journals/{journalId}/reversal")
    public JournalView reverse(
            @RequestAttribute(Caller.ATTRIBUTE) Caller caller,
            @PathVariable UUID journalId,
            @RequestHeader(name = MODE_HEADER, required = false) String mode,
            @RequestBody ReversalRequest request) {
        caller.require(LedgerPermissions.POST);
        return commands.reverse(
                caller.scope(request.tenantId(), request.bookId()),
                journalId,
                request.postingKey(),
                required(request.operationId()),
                new IntentDeclaration(request.intentHash(), null),
                reassertion(mode));
    }

    @GetMapping("/journals/{journalId}")
    public JournalView get(
            @RequestAttribute(Caller.ATTRIBUTE) Caller caller,
            @PathVariable UUID journalId,
            @RequestParam UUID tenantId,
            @RequestParam UUID bookId) {
        caller.require(LedgerPermissions.READ);
        return queries.get(caller.scope(tenantId, bookId), journalId);
    }

    /**
     * Read only and idempotent: the journal that a posting key created, for the operation and the intent that
     * the caller names (ADR-024). It never writes and it is answered in every recovery phase.
     */
    @GetMapping("/journals/by-posting-key/{postingKey}")
    public OwnerReceipt receipt(
            @RequestAttribute(Caller.ATTRIBUTE) Caller caller,
            @PathVariable String postingKey,
            @RequestParam UUID tenantId,
            @RequestParam UUID bookId,
            @RequestParam UUID operationId,
            @RequestParam String intentHash) {
        caller.require(LedgerPermissions.RECEIPT_READ);
        if (!intentHash.matches("[0-9a-f]{64}")) {
            throw Problem.invalid("INVALID_REQUEST", "A well-formed intent fingerprint is required");
        }
        if (!postingKey.matches("[A-Za-z0-9._:-]{1,160}")) {
            throw Problem.invalid("INVALID_COMMAND_KEY", "A well-formed posting key is required");
        }
        return queries.receipt(caller.scope(tenantId, bookId), postingKey, operationId, intentHash);
    }

    @GetMapping("/positions/player-cash/{walletId}")
    public Position position(
            @RequestAttribute(Caller.ATTRIBUTE) Caller caller,
            @PathVariable UUID walletId,
            @RequestParam UUID tenantId,
            @RequestParam UUID bookId,
            @RequestParam String currency) {
        caller.require(LedgerPermissions.READ);
        CurrencyUnit unit = CurrencyUnit.of(currency);
        return new Position(
                walletId, unit.code(), queries.playerCashPosition(caller.scope(tenantId, bookId), walletId, unit));
    }

    public record PlayerCashReferences(List<PlayerCashReferenceView> references) {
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
        caller.require(LedgerPermissions.READ);
        return new PlayerCashReferences(
                queries.playerCashReferences(caller.scope(tenantId, bookId), afterRef, afterCurrency, page(limit)));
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
        caller.require(LedgerPermissions.READ);
        // Without a limit the answer is complete. A client that does not follow pages must never
        // mistake a truncated history for drift.
        int size = limit == null ? UNPAGED : page(limit);
        return queries.playerCashJournals(
                caller.scope(tenantId, bookId), walletId, CurrencyUnit.of(currency), after, size);
    }

    public record JournalFacts(List<JournalFactView> journals) {
        public JournalFacts {
            journals = List.copyOf(journals);
        }
    }

    @GetMapping("/positions/player-cash/{walletId}/journal-facts")
    public JournalFacts journalFacts(
            @RequestAttribute(Caller.ATTRIBUTE) Caller caller,
            @PathVariable UUID walletId,
            @RequestParam UUID tenantId,
            @RequestParam UUID bookId,
            @RequestParam String currency) {
        caller.require(LedgerPermissions.READ);
        return new JournalFacts(
                queries.journalFacts(caller.scope(tenantId, bookId), walletId, CurrencyUnit.of(currency)));
    }

    /** Leaves room for the one extra row that detects a further page. */
    private static final int UNPAGED = Integer.MAX_VALUE - 1;

    private static int page(int limit) {
        if (limit < 1 || limit > 1000) {
            throw Problem.invalid("INVALID_REQUEST", "The limit must be between 1 and 1000");
        }
        return limit;
    }

    /** What the sender says its command is. Only Transactions can send an effect, and only a reassertion says so. */
    private static final String MODE_HEADER = "Ebenyra-Recovery-Mode";

    private static boolean reassertion(String header) {
        if (header == null) {
            return false;
        }
        if (header.equals("REASSERT")) {
            return true;
        }
        throw Problem.invalid("INVALID_REQUEST", "The recovery mode of a command is REASSERT or absent");
    }

    private static UUID required(UUID value) {
        if (value == null) {
            throw Problem.invalid("INVALID_REQUEST", "A required identifier is missing");
        }
        return value;
    }
}
