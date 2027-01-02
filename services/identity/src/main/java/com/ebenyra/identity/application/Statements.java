package com.ebenyra.identity.application;

import com.ebenyra.common.domain.identity.DerivedId;
import com.ebenyra.identity.application.port.Governance;
import com.ebenyra.identity.application.port.Signatures;
import com.ebenyra.identity.application.port.Subjects;
import com.ebenyra.identity.domain.TenantStatement;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

/**
 * Statements of the tenant recovery authority (D012-14): signed by the registered key, for this environment,
 * deployment, tenant and epoch, naming the person, single use and for at most 24 hours.
 */
class Statements {

    private static final Duration LONGEST = Duration.ofHours(24);

    private final Governance governance;
    private final Subjects subjects;
    private final Signatures signatures;
    private final Bootstrap.Settings settings;
    private final Clock clock;

    Statements(
            Governance governance, Subjects subjects, Signatures signatures, Bootstrap.Settings settings, Clock clock) {
        this.governance = governance;
        this.subjects = subjects;
        this.signatures = signatures;
        this.settings = settings;
        this.clock = clock;
    }

    /** The statement of the request when it is signed and of this place and time. */
    Optional<TenantStatement> verified(ChangeKind.Request request, UUID tenantId) {
        String text = request.data().get("statement");
        var key = tenantId == null ? Optional.<Governance.RecoveryKey>empty() : governance.recoveryKey(tenantId);
        if (text == null
                || key.isEmpty()
                || outdated(tenantId, key.get())
                || !signatures.verifies(
                        key.get().publicKey(), text, request.data().get("signature"))) {
            return Optional.empty();
        }
        Instant now = clock.instant();
        return TenantStatement.parse(text)
                .filter(statement -> TenantStatement.RESTORE.equals(statement.purpose())
                        && !settings.environment().isBlank()
                        && settings.environment().equals(statement.environment())
                        && settings.deployment().equals(statement.deployment())
                        && tenantId.equals(statement.tenantId())
                        && statement.epoch() == request.epoch()
                        && statement.expires().isAfter(now)
                        && !statement.expires().isAfter(now.plus(LONGEST)));
    }

    /** A key that S01 saw replaced before a restore signs nothing any more. */
    private boolean outdated(UUID tenantId, Governance.RecoveryKey key) {
        return governance
                .witnessedKey(tenantId)
                .filter(seen -> seen.version() > key.version()
                        || (seen.version() == key.version()
                                && !seen.fingerprint().equals(key.fingerprint())))
                .isPresent();
    }

    boolean stands(ChangeKind.Request request, UUID tenantId, UUID subjectId) {
        String email = subjects.find(subjectId).map(Subjects.Subject::email).orElse("");
        return verified(request, tenantId)
                .filter(statement -> statement.appointees().stream()
                        .anyMatch(appointee -> appointee.subjectId().equals(subjectId)
                                && appointee.email().equals(email)))
                .isPresent();
    }

    /** Records the use for this person; a statement that was used is refused. Nothing happens without one. */
    void spend(ChangeKind.Request request, UUID tenantId, UUID subjectId) {
        if (!stands(request, tenantId, subjectId)) {
            return;
        }
        TenantStatement statement = verified(request, tenantId).orElseThrow();
        UUID use = DerivedId.of("tenant-statement/1", statement.id().toString(), subjectId.toString());
        if (!governance.useStatement(use, tenantId, statement.purpose(), clock.instant())) {
            throw Denied.conflict("STATEMENT_USED");
        }
    }
}
