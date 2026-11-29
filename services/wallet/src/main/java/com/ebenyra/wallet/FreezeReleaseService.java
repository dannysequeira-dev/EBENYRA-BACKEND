package com.ebenyra.wallet;

import com.ebenyra.platform.ApiException;
import com.ebenyra.platform.Caller;
import com.ebenyra.platform.CallerPolicy;
import com.ebenyra.platform.Outbox;
import com.ebenyra.platform.ServiceAuthProperties;
import com.ebenyra.platform.core.Scope;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Releases a frozen wallet: requested by one credential, approved by another. A release changes no
 * balance and proves nothing about the drift; if the drift remains, the next reconciliation run
 * freezes the wallet again. No credential holds these permissions in the shipped configuration,
 * because the evidence policy and staff identity (S02, S32) are not decided yet.
 */
@Service
public class FreezeReleaseService {

    static final String FREEZE = "wallet:freeze";
    static final String REQUEST = "wallet:unfreeze:request";
    static final String APPROVE = "wallet:unfreeze:approve";

    private final JdbcClient jdbc;
    private final Outbox outbox;

    public FreezeReleaseService(JdbcClient jdbc, Outbox outbox, ServiceAuthProperties auth) {
        CallerPolicy.requireExplicitScopes(auth, Set.of(FREEZE, REQUEST, APPROVE));
        CallerPolicy.requireSeparation(auth, REQUEST, APPROVE);
        CallerPolicy.requireSeparation(auth, FREEZE, APPROVE);
        this.jdbc = jdbc;
        this.outbox = outbox;
    }

    private record Frozen(boolean frozen, long sequence, long version) {}

    @Transactional
    public UUID request(Caller caller, Scope scope, UUID walletId, String reason) {
        caller.require(REQUEST);
        if (reason == null || reason.isBlank() || reason.length() > 200) {
            throw ApiException.invalid("REASON_REQUIRED", "A reason of up to 200 characters is required");
        }
        Frozen wallet = lockFrozen(scope, walletId);
        UUID id = UUID.randomUUID();
        int inserted = jdbc.sql("""
                        INSERT INTO unfreeze_request (id, tenant_id, book_id, wallet_id,
                            freeze_sequence, requested_by, reason)
                        VALUES (:id, :tenant, :book, :wallet, :sequence, :by, :reason)
                        ON CONFLICT (wallet_id, freeze_sequence) DO NOTHING""")
                .param("id", id)
                .param("tenant", scope.tenantId())
                .param("book", scope.bookId())
                .param("wallet", walletId)
                .param("sequence", wallet.sequence())
                .param("by", caller.name())
                .param("reason", reason)
                .update();
        if (inserted == 0) {
            throw ApiException.conflict("RELEASE_ALREADY_REQUESTED", "This freeze already has a request");
        }
        return id;
    }

    @Transactional
    public void approve(Caller caller, Scope scope, UUID walletId, UUID requestId) {
        caller.require(APPROVE);
        Frozen wallet = lockFrozen(scope, walletId);
        Optional<String> requester = jdbc.sql("""
                        SELECT requested_by FROM unfreeze_request WHERE id = :id AND wallet_id = :wallet
                            AND freeze_sequence = :sequence AND approved_by IS NULL""")
                .param("id", requestId)
                .param("wallet", walletId)
                .param("sequence", wallet.sequence())
                .query(String.class)
                .optional();
        if (requester.isEmpty()) {
            throw ApiException.conflict("RELEASE_REQUEST_NOT_PENDING", "No pending request matches the current freeze");
        }
        if (requester.get().equals(caller.name())) {
            throw new ApiException(
                    HttpStatus.FORBIDDEN, "SAME_PRINCIPAL", "The requester cannot approve the request", false);
        }
        jdbc.sql("UPDATE unfreeze_request SET approved_by = :by, approved_at = now() WHERE id = :id")
                .param("by", caller.name())
                .param("id", requestId)
                .update();
        jdbc.sql("""
                        UPDATE wallet_account SET status = 'ACTIVE', frozen_reason = NULL,
                            version = version + 1
                        WHERE id = :id""").param("id", walletId).update();
        outbox.append(
                scope,
                "WalletUnfrozen",
                "Wallet",
                walletId,
                wallet.version() + 1,
                Map.of("requestId", requestId.toString()));
    }

    /** Locks the wallet, so that a concurrent freeze and a release cannot interleave. */
    private Frozen lockFrozen(Scope scope, UUID walletId) {
        Frozen wallet = jdbc.sql("""
                        SELECT status = 'FROZEN' AS frozen, freeze_sequence, version FROM wallet_account
                        WHERE id = :id AND tenant_id = :tenant AND book_id = :book FOR UPDATE""")
                .param("id", walletId)
                .param("tenant", scope.tenantId())
                .param("book", scope.bookId())
                .query((row, n) ->
                        new Frozen(row.getBoolean("frozen"), row.getLong("freeze_sequence"), row.getLong("version")))
                .optional()
                .orElseThrow(ApiException::notFound);
        if (!wallet.frozen()) {
            throw ApiException.conflict("WALLET_NOT_FROZEN", "The wallet is not frozen");
        }
        return wallet;
    }
}
