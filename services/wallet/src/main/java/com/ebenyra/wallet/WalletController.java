package com.ebenyra.wallet;

import com.ebenyra.money.CurrencyUnit;
import com.ebenyra.money.Money;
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
@RequestMapping("/internal/v1/wallets")
public class WalletController {

    /** Leaves room for the one extra row that detects a further page. */
    private static final int UNPAGED = Integer.MAX_VALUE - 1;

    private final WalletService wallets;

    public WalletController(WalletService wallets) {
        this.wallets = wallets;
    }

    public record OpenRequest(UUID tenantId, UUID bookId, UUID playerRef, String currency) {}

    public record HoldRequest(
            UUID tenantId,
            UUID bookId,
            String commandKey,
            UUID operationId,
            UUID holdId,
            String amount,
            String currency) {}

    public record CaptureRequest(
            UUID tenantId,
            UUID bookId,
            String commandKey,
            UUID operationId,
            UUID journalId,
            String capture,
            String release,
            String credit,
            String currency) {}

    public record ReleaseRequest(UUID tenantId, UUID bookId, String commandKey, UUID operationId) {}

    public record CreditRequest(
            UUID tenantId,
            UUID bookId,
            String commandKey,
            UUID operationId,
            UUID journalId,
            String amount,
            String currency) {}

    @PostMapping
    public WalletView open(@RequestAttribute(Caller.ATTRIBUTE) Caller caller, @RequestBody OpenRequest request) {
        caller.require("wallet:open");
        return wallets.open(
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
        caller.require("wallet:audit");
        if (limit < 1 || limit > 500) {
            throw ApiException.invalid("INVALID_REQUEST", "The limit must be between 1 and 500");
        }
        return new WalletPage(wallets.list(caller.scope(tenantId, bookId), after, limit));
    }

    @GetMapping("/{walletId}/audit")
    public WalletAudit audit(
            @RequestAttribute(Caller.ATTRIBUTE) Caller caller,
            @PathVariable UUID walletId,
            @RequestParam UUID tenantId,
            @RequestParam UUID bookId,
            @RequestParam(required = false) UUID after,
            @RequestParam(required = false) Integer limit) {
        caller.require("wallet:audit");
        if (limit != null && (limit < 1 || limit > 1000)) {
            throw ApiException.invalid("INVALID_REQUEST", "The limit must be between 1 and 1000");
        }
        // Without a limit the answer is complete. A client that does not follow pages must never
        // mistake a truncated history for drift.
        int size = limit == null ? UNPAGED : limit;
        return wallets.audit(caller.scope(tenantId, bookId), walletId, after, size);
    }

    @PostMapping("/{walletId}/freeze")
    public void freeze(
            @RequestAttribute(Caller.ATTRIBUTE) Caller caller,
            @PathVariable UUID walletId,
            @RequestBody FreezeRequest request) {
        caller.require("wallet:freeze");
        wallets.freeze(caller.scope(request.tenantId(), request.bookId()), walletId, request.reason());
    }

    @GetMapping("/{walletId}")
    public WalletView get(
            @RequestAttribute(Caller.ATTRIBUTE) Caller caller,
            @PathVariable UUID walletId,
            @RequestParam UUID tenantId,
            @RequestParam UUID bookId) {
        caller.require("wallet:read");
        return wallets.get(caller.scope(tenantId, bookId), walletId);
    }

    @PostMapping("/{walletId}/holds")
    public CommandResult hold(
            @RequestAttribute(Caller.ATTRIBUTE) Caller caller,
            @PathVariable UUID walletId,
            @RequestBody HoldRequest request) {
        caller.require("wallet:write");
        CurrencyUnit currency = CurrencyUnit.of(request.currency());
        return wallets.hold(
                caller.scope(request.tenantId(), request.bookId()),
                walletId,
                request.commandKey(),
                required(request.operationId()),
                required(request.holdId()),
                Money.parse(request.amount(), currency));
    }

    @PostMapping("/{walletId}/holds/{holdId}/capture")
    public CommandResult capture(
            @RequestAttribute(Caller.ATTRIBUTE) Caller caller,
            @PathVariable UUID walletId,
            @PathVariable UUID holdId,
            @RequestBody CaptureRequest request) {
        caller.require("wallet:write");
        CurrencyUnit currency = CurrencyUnit.of(request.currency());
        return wallets.capture(
                caller.scope(request.tenantId(), request.bookId()),
                walletId,
                holdId,
                request.commandKey(),
                required(request.operationId()),
                required(request.journalId()),
                Money.parse(request.capture(), currency),
                Money.parse(request.release(), currency),
                Money.parse(request.credit(), currency));
    }

    @PostMapping("/{walletId}/holds/{holdId}/release")
    public CommandResult release(
            @RequestAttribute(Caller.ATTRIBUTE) Caller caller,
            @PathVariable UUID walletId,
            @PathVariable UUID holdId,
            @RequestBody ReleaseRequest request) {
        caller.require("wallet:write");
        return wallets.release(
                caller.scope(request.tenantId(), request.bookId()),
                walletId,
                holdId,
                request.commandKey(),
                required(request.operationId()));
    }

    @PostMapping("/{walletId}/credits")
    public CommandResult credit(
            @RequestAttribute(Caller.ATTRIBUTE) Caller caller,
            @PathVariable UUID walletId,
            @RequestBody CreditRequest request) {
        caller.require("wallet:write");
        return wallets.credit(
                caller.scope(request.tenantId(), request.bookId()),
                walletId,
                request.commandKey(),
                required(request.operationId()),
                required(request.journalId()),
                Money.parse(request.amount(), CurrencyUnit.of(request.currency())));
    }

    private static UUID required(UUID value) {
        if (value == null) {
            throw ApiException.invalid("INVALID_REQUEST", "A required identifier is missing");
        }
        return value;
    }
}
