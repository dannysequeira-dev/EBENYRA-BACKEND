package com.ebenyra.recoverycontrol.application;

import com.ebenyra.common.application.ports.UnitOfWork;
import com.ebenyra.common.domain.exceptions.Problem;
import com.ebenyra.common.domain.identity.Digests;
import com.ebenyra.recoverycontrol.application.port.Approvals;
import com.ebenyra.recoverycontrol.application.port.AuthorityKeys;
import com.ebenyra.recoverycontrol.application.port.ControlLog;
import com.ebenyra.recoverycontrol.application.port.Revocations;
import com.ebenyra.recoverycontrol.application.port.TrustAnchors;
import com.ebenyra.recoverycontrol.domain.AuthorityKey;
import com.ebenyra.recoverycontrol.domain.ControlHead;
import com.ebenyra.recoverycontrol.domain.KeptApproval;
import com.ebenyra.recoverycontrol.domain.RecoveryPhase;
import com.ebenyra.recoverycontrol.domain.RevocationStatement;
import com.ebenyra.recoverycontrol.domain.SignedTrustDocument;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Records revocations, effective at once. A revocation only removes trust, so one root or the key
 * itself may make it; at worst a single compromised root stops reopening, which is the safe side.
 */
public class RevocationService {

    private static final Logger LOG = LoggerFactory.getLogger(RevocationService.class);

    private static final String SYSTEM = "control-plane";

    private final RecoveryContext context;
    private final CurrentAuthorities authorities;
    private final TrustAnchors anchors;
    private final ApprovalVoiding voiding;
    private final RefusalAudit audit;
    private final IncidentService incidents;
    private final Approvals approvals;
    private final AuthorityKeys keys;
    private final Revocations revocations;
    private final ControlLog log;
    private final UnitOfWork transaction;

    public RevocationService(
            RecoveryContext context,
            CurrentAuthorities authorities,
            TrustAnchors anchors,
            ApprovalVoiding voiding,
            RefusalAudit audit,
            IncidentService incidents,
            Approvals approvals,
            AuthorityKeys keys,
            Revocations revocations,
            ControlLog log,
            UnitOfWork transaction) {
        this.context = context;
        this.authorities = authorities;
        this.anchors = anchors;
        this.voiding = voiding;
        this.audit = audit;
        this.incidents = incidents;
        this.approvals = approvals;
        this.keys = keys;
        this.revocations = revocations;
        this.log = log;
        this.transaction = transaction;
    }

    /** @param signature Base64 over exactly the statement bytes */
    public RevocationReceipt revoke(byte[] bytes, String signature, String actor) {
        return audit.audited("REVOCATION_REFUSED", "-", Digests.sha256Hex(bytes), actor, () -> {
            RevocationStatement statement = RevocationStatement.parse(bytes);
            return transaction.call(() -> record(statement, signature, actor));
        });
    }

    private RevocationReceipt record(RevocationStatement statement, String signature, String actor) {
        ControlHead head = context.lockedHead();
        if (!statement.identity().equals(head.identity())) {
            throw Problem.invalid("INVALID_REVOCATION", "The revocation is for another environment or deployment");
        }
        AuthorityKey key = keys.all().stream()
                .filter(candidate -> candidate.keyId().equals(statement.key().keyId())
                        && candidate.keyVersion() == statement.key().version())
                .findFirst()
                .orElseThrow(Problem::notFound);
        statement.requireSignedByOneOf(signature, signers(head, key));

        Optional<String> earlier = revocations.statementWithNonce(statement.nonce());
        if (earlier.isPresent() && !earlier.get().equals(statement.digest())) {
            throw Problem.conflict("APPROVAL_REPLAYED", "The nonce of this revocation was used before");
        }
        if (revocations.recorded(statement.key(), statement.reason())) {
            return receipt(statement, 0, Optional.empty());
        }
        long sequence = log.enter("KEY_REVOKED", statement.statement().bytes(), actor);
        revocations.keep(statement, signature, sequence);
        LOG.warn(
                "Authority key {} version {} revoked: {}",
                statement.key().keyId(),
                statement.key().version(),
                statement.reason());

        List<KeptApproval> voided = new ArrayList<>(voiding.voidPending(
                waiting -> waiting.approval().statement().key().equals(statement.key()), "KEY_REVOKED", actor));
        if (statement.reason() != RevocationStatement.Reason.COMPROMISED) {
            return receipt(statement, voided.size(), Optional.empty());
        }
        // Whoever holds the key may have steered what the other authority was shown.
        Set<UUID> affected = voided.stream()
                .map(approval -> approval.approval().statement().incident())
                .collect(Collectors.toSet());
        voided.addAll(voiding.voidPending(
                waiting -> affected.contains(waiting.approval().statement().incident()),
                "COUNTERPART_OF_COMPROMISED_KEY",
                actor));
        return receipt(statement, voided.size(), fenceIfItReopened(head, statement));
    }

    /** If the compromised key took part in opening the current epoch, that opening is not trusted. */
    private Optional<UUID> fenceIfItReopened(ControlHead head, RevocationStatement statement) {
        boolean reopenedWithIt = head.phase() == RecoveryPhase.OPEN
                && head.incident()
                        .map(id -> approvals.consumed(id).stream()
                                .anyMatch(approval ->
                                        approval.approval().statement().key().equals(statement.key())))
                        .orElse(false);
        if (!reopenedWithIt) {
            return Optional.empty();
        }
        UUID incident = UUID.randomUUID();
        incidents.initiate(incident, "A compromised key took part in the reopening", SYSTEM);
        return Optional.of(incident);
    }

    /** The public keys whose signature counts: the key itself and each configured current root. */
    private List<String> signers(ControlHead head, AuthorityKey key) {
        SignedTrustDocument current = authorities.signedTrust(head.trustVersion());
        List<String> signers = new ArrayList<>(List.of(key.publicKey()));
        if (anchors.accepted().acceptsTechnical(current.technicalRootKey())) {
            signers.add(current.technicalRootKey());
        }
        if (anchors.accepted().acceptsFinancial(current.financialRootKey())) {
            signers.add(current.financialRootKey());
        }
        return signers;
    }

    private static RevocationReceipt receipt(RevocationStatement statement, int voided, Optional<UUID> initiated) {
        return new RevocationReceipt(
                statement.key().keyId(),
                statement.key().version(),
                statement.reason().name(),
                voided,
                initiated.map(UUID::toString).orElse(null));
    }
}
