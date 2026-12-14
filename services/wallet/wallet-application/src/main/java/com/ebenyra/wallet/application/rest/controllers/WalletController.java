package com.ebenyra.wallet.application.rest.controllers;

import com.ebenyra.common.domain.exceptions.Problem;
import com.ebenyra.common.domain.money.CurrencyUnit;
import com.ebenyra.common.domain.money.Money;
import com.ebenyra.infrastructure.platform.Caller;
import com.ebenyra.wallet.domain.service.dto.WalletPermissions;
import com.ebenyra.wallet.domain.service.dto.command.CaptureAmounts;
import com.ebenyra.wallet.domain.service.dto.response.CommandResult;
import com.ebenyra.wallet.domain.service.dto.response.OwnerReceipt;
import com.ebenyra.wallet.domain.service.dto.response.WalletAudit;
import com.ebenyra.wallet.domain.service.dto.response.WalletHolds;
import com.ebenyra.wallet.domain.service.dto.response.WalletRecoveryEvidence;
import com.ebenyra.wallet.domain.service.dto.response.WalletView;
import com.ebenyra.wallet.domain.service.ports.input.service.WalletCommandService;
import com.ebenyra.wallet.domain.service.ports.input.service.WalletQueryService;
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
@RequestMapping("/internal/v1/wallets")
public class WalletController {

    /** Leaves room for the one extra row that detects a further page. */
    private static final int UNPAGED = Integer.MAX_VALUE - 1;

    private final WalletCommandService commands;
    private final WalletQueryService queries;

    public WalletController(WalletCommandService commands, WalletQueryService queries) {
        this.commands = commands;
        this.queries = queries;
    }

    public record OpenRequest(UUID tenantId, UUID bookId, UUID playerRef, String currency) {}

    public record HoldRequest(
            UUID tenantId,
            UUID bookId,
            String commandKey,
            UUID operationId,
            UUID holdId,
            String amount,
            String currency,
            String intentHash) {}

    public record CaptureRequest(
            UUID tenantId,
            UUID bookId,
            String commandKey,
            UUID operationId,
            UUID journalId,
            String capture,
            String release,
            String credit,
            String currency,
            String intentHash) {}

    public record ReleaseRequest(UUID tenantId, UUID bookId, String commandKey, UUID operationId, String intentHash) {}

    public record BindingRequest(UUID tenantId, UUID bookId, String commandKey, UUID operationId, String intentHash) {}

    public record CreditRequest(
            UUID tenantId,
            UUID bookId,
            String commandKey,
            UUID operationId,
            UUID journalId,
            String amount,
            String currency,
            String intentHash) {}

    @PostMapping
    public WalletView open(@RequestAttribute(Caller.ATTRIBUTE) Caller caller, @RequestBody OpenRequest request) {
        caller.require(WalletPermissions.OPEN);
        return commands.open(
                caller.scope(request.tenantId(), request.bookId()),
                required(request.playerRef()),
                CurrencyUnit.of(request.currency()));
    }

    public record FreezeRequest(UUID tenantId, UUID bookId, String reason) {}

    public record WalletPage(List<UUID> walletIds) {
        public WalletPage {
            walletIds = List.copyOf(walletIds);
        }
    }

    @GetMapping
    public WalletPage list(
            @RequestAttribute(Caller.ATTRIBUTE) Caller caller,
            @RequestParam UUID tenantId,
            @RequestParam UUID bookId,
            @RequestParam(required = false) UUID after,
            @RequestParam(defaultValue = "100") int limit) {
        caller.require(WalletPermissions.AUDIT);
        if (limit < 1 || limit > 500) {
            throw Problem.invalid("INVALID_REQUEST", "The limit must be between 1 and 500");
        }
        return new WalletPage(queries.list(caller.scope(tenantId, bookId), after, limit));
    }

    @GetMapping("/{walletId}/audit")
    public WalletAudit audit(
            @RequestAttribute(Caller.ATTRIBUTE) Caller caller,
            @PathVariable UUID walletId,
            @RequestParam UUID tenantId,
            @RequestParam UUID bookId,
            @RequestParam(required = false) UUID after,
            @RequestParam(required = false) Integer limit) {
        caller.require(WalletPermissions.AUDIT);
        if (limit != null && (limit < 1 || limit > 1000)) {
            throw Problem.invalid("INVALID_REQUEST", "The limit must be between 1 and 1000");
        }
        // Without a limit the answer is complete. A client that does not follow pages must never
        // mistake a truncated history for drift.
        int size = limit == null ? UNPAGED : limit;
        return queries.audit(caller.scope(tenantId, bookId), walletId, after, size);
    }

    @GetMapping("/{walletId}/holds")
    public WalletHolds holds(
            @RequestAttribute(Caller.ATTRIBUTE) Caller caller,
            @PathVariable UUID walletId,
            @RequestParam UUID tenantId,
            @RequestParam UUID bookId) {
        caller.require(WalletPermissions.AUDIT);
        return queries.holds(caller.scope(tenantId, bookId), walletId);
    }

    @GetMapping("/{walletId}/recovery-evidence")
    public WalletRecoveryEvidence recoveryEvidence(
            @RequestAttribute(Caller.ATTRIBUTE) Caller caller,
            @PathVariable UUID walletId,
            @RequestParam UUID tenantId,
            @RequestParam UUID bookId) {
        caller.require(WalletPermissions.AUDIT);
        return queries.recoveryEvidence(caller.scope(tenantId, bookId), walletId);
    }

    /**
     * Read only and idempotent: what this Wallet recorded under the command key of an original effect, for
     * the operation and the intent that the caller names (ADR-024). It never writes and it is answered in
     * every recovery phase. The wallet in the path scopes the question; a receipt is found by its key.
     */
    @GetMapping("/{walletId}/receipts/{commandKey}")
    public OwnerReceipt receipt(
            @RequestAttribute(Caller.ATTRIBUTE) Caller caller,
            @PathVariable UUID walletId,
            @PathVariable String commandKey,
            @RequestParam UUID tenantId,
            @RequestParam UUID bookId,
            @RequestParam UUID operationId,
            @RequestParam String intentHash) {
        caller.require(WalletPermissions.RECEIPT_READ);
        if (!intentHash.matches("[0-9a-f]{64}")) {
            throw Problem.invalid("INVALID_REQUEST", "A well-formed intent fingerprint is required");
        }
        if (!commandKey.matches("[A-Za-z0-9._:-]{1,160}")) {
            throw Problem.invalid("INVALID_COMMAND_KEY", "A well-formed command key is required");
        }
        return queries.receipt(caller.scope(tenantId, bookId), walletId, commandKey, operationId, intentHash);
    }

    @PostMapping("/{walletId}/freeze")
    public void freeze(
            @RequestAttribute(Caller.ATTRIBUTE) Caller caller,
            @PathVariable UUID walletId,
            @RequestBody FreezeRequest request) {
        caller.require(WalletPermissions.FREEZE);
        commands.freeze(caller.scope(request.tenantId(), request.bookId()), walletId, request.reason());
    }

    @GetMapping("/{walletId}")
    public WalletView get(
            @RequestAttribute(Caller.ATTRIBUTE) Caller caller,
            @PathVariable UUID walletId,
            @RequestParam UUID tenantId,
            @RequestParam UUID bookId) {
        caller.require(WalletPermissions.READ);
        return queries.get(caller.scope(tenantId, bookId), walletId);
    }

    @PostMapping("/{walletId}/holds")
    public CommandResult hold(
            @RequestAttribute(Caller.ATTRIBUTE) Caller caller,
            @PathVariable UUID walletId,
            @RequestHeader(name = MODE_HEADER, required = false) String mode,
            @RequestBody HoldRequest request) {
        caller.require(WalletPermissions.WRITE);
        CurrencyUnit currency = CurrencyUnit.of(request.currency());
        return commands.hold(
                caller.scope(request.tenantId(), request.bookId()),
                walletId,
                request.commandKey(),
                required(request.operationId()),
                required(request.holdId()),
                Money.parse(request.amount(), currency),
                request.intentHash(),
                reassertion(mode));
    }

    @PostMapping("/{walletId}/holds/{holdId}/capture")
    public CommandResult capture(
            @RequestAttribute(Caller.ATTRIBUTE) Caller caller,
            @PathVariable UUID walletId,
            @PathVariable UUID holdId,
            @RequestHeader(name = MODE_HEADER, required = false) String mode,
            @RequestBody CaptureRequest request) {
        caller.require(WalletPermissions.WRITE);
        CurrencyUnit currency = CurrencyUnit.of(request.currency());
        return commands.capture(
                caller.scope(request.tenantId(), request.bookId()),
                walletId,
                holdId,
                request.commandKey(),
                required(request.operationId()),
                required(request.journalId()),
                new CaptureAmounts(
                        Money.parse(request.capture(), currency),
                        Money.parse(request.release(), currency),
                        Money.parse(request.credit(), currency)),
                request.intentHash(),
                reassertion(mode));
    }

    @PostMapping("/{walletId}/holds/{holdId}/release")
    public CommandResult release(
            @RequestAttribute(Caller.ATTRIBUTE) Caller caller,
            @PathVariable UUID walletId,
            @PathVariable UUID holdId,
            @RequestHeader(name = MODE_HEADER, required = false) String mode,
            @RequestBody ReleaseRequest request) {
        caller.require(WalletPermissions.WRITE);
        return commands.release(
                caller.scope(request.tenantId(), request.bookId()),
                walletId,
                holdId,
                request.commandKey(),
                required(request.operationId()),
                request.intentHash(),
                reassertion(mode));
    }

    /** Takes the decision of a hold for an operation before the operation is journaled (ADR-019). */
    @PostMapping("/{walletId}/holds/{holdId}/binding")
    public CommandResult bind(
            @RequestAttribute(Caller.ATTRIBUTE) Caller caller,
            @PathVariable UUID walletId,
            @PathVariable UUID holdId,
            @RequestHeader(name = MODE_HEADER, required = false) String mode,
            @RequestBody BindingRequest request) {
        caller.require(WalletPermissions.WRITE);
        return commands.bind(
                caller.scope(request.tenantId(), request.bookId()),
                walletId,
                holdId,
                request.commandKey(),
                required(request.operationId()),
                request.intentHash(),
                reassertion(mode));
    }

    @PostMapping("/{walletId}/credits")
    public CommandResult credit(
            @RequestAttribute(Caller.ATTRIBUTE) Caller caller,
            @PathVariable UUID walletId,
            @RequestHeader(name = MODE_HEADER, required = false) String mode,
            @RequestBody CreditRequest request) {
        caller.require(WalletPermissions.WRITE);
        return commands.credit(
                caller.scope(request.tenantId(), request.bookId()),
                walletId,
                request.commandKey(),
                required(request.operationId()),
                required(request.journalId()),
                Money.parse(request.amount(), CurrencyUnit.of(request.currency())),
                request.intentHash(),
                reassertion(mode));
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
