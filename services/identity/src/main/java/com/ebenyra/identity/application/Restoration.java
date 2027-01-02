package com.ebenyra.identity.application;

import com.ebenyra.common.application.ports.UnitOfWork;
import com.ebenyra.identity.application.port.Governance;
import com.ebenyra.identity.application.port.Journal;
import com.ebenyra.identity.application.port.SubjectSecuritySource;
import com.ebenyra.identity.application.port.Subjects;
import com.ebenyra.identity.domain.SubjectState;
import java.time.Clock;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Collectors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * The import of a new epoch (C3 clarification 15, ADR-032). What S01 read before the restore only ever restricts: a
 * lock, a disabling or a change of credentials that the backup does not hold locks or disables the subject again, marks
 * are set again and the newest recovery key of each tenant is kept, so that an older one signs nothing. Nothing is
 * unlocked, unmarked or granted by it.
 */
public class Restoration {

    private static final Logger LOG = LoggerFactory.getLogger(Restoration.class);
    private static final Call SYSTEM = new Call("identity", null, null);
    private static final List<String> STATES = List.of("SubjectLocked", "SubjectUnlocked", "SubjectDisabled");

    private final UnitOfWork transaction;
    private final EpochGate epochs;
    private final Journal journal;
    private final Subjects subjects;
    private final Governance governance;
    private final Records records;
    private final SubjectSecuritySource source;
    private final Clock clock;

    public Restoration(
            UnitOfWork transaction,
            EpochGate epochs,
            Journal journal,
            Subjects subjects,
            Governance governance,
            Records records,
            SubjectSecuritySource source,
            Clock clock) {
        this.transaction = transaction;
        this.epochs = epochs;
        this.journal = journal;
        this.subjects = subjects;
        this.governance = governance;
        this.records = records;
        this.source = source;
        this.clock = clock;
    }

    /** Does nothing unless an import is pending. A failure leaves it pending. */
    public void importPending() {
        Journal.Epochs seen = epochs.openForImport();
        if (seen.imported() >= seen.security()) {
            return;
        }
        List<SubjectSecuritySource.Page> pages = new ArrayList<>();
        UUID after = null;
        do {
            SubjectSecuritySource.Page page = source.read(after);
            pages.add(page);
            after = page.next();
        } while (after != null);
        transaction.run(() -> apply(seen.security(), pages));
    }

    private void apply(long epoch, List<SubjectSecuritySource.Page> pages) {
        Journal.Epochs held = journal.lockEpochsForOpening();
        if (held.security() != epoch || held.imported() >= epoch) {
            return;
        }
        var now = clock.instant();
        for (SubjectSecuritySource.Page page : pages) {
            page.marks().forEach(tenant -> {
                governance.lockTenant(tenant);
                governance.mark(tenant, now);
            });
            page.keys().forEach(key -> {
                governance.lockTenant(key.tenantId());
                governance.witnessKey(key.tenantId(), key.version(), key.fingerprint());
            });
        }
        Map<UUID, List<SubjectSecuritySource.Fact>> bySubject = pages.stream()
                .flatMap(page -> page.facts().stream())
                .collect(Collectors.groupingBy(SubjectSecuritySource.Fact::subjectId));
        int restricted = 0;
        for (var entry : bySubject.entrySet()) {
            if (restrict(entry.getKey(), entry.getValue(), held)) {
                restricted++;
            }
        }
        journal.audit(new Journal.Audit(
                "SYSTEM",
                null,
                "identity",
                null,
                null,
                "epoch.import",
                true,
                "subjects=" + restricted,
                epoch,
                null,
                null,
                now));
        journal.imported(epoch);
        LOG.warn("Security epoch {} imported; {} subjects are restricted again", epoch, restricted);
    }

    private boolean restrict(UUID id, List<SubjectSecuritySource.Fact> facts, Journal.Epochs held) {
        var state = facts.stream()
                .filter(fact -> STATES.contains(fact.type()))
                .max(Comparator.comparingLong(SubjectSecuritySource.Fact::epoch)
                        .thenComparingLong(SubjectSecuritySource.Fact::position));
        boolean lostRestriction = state.filter(fact -> lost(fact, held) && !"SubjectUnlocked".equals(fact.type()))
                .isPresent();
        boolean lostCredential =
                facts.stream().anyMatch(fact -> "CredentialChanged".equals(fact.type()) && lost(fact, held));
        if (!lostRestriction && !lostCredential) {
            return false;
        }
        var subject = subjects.lock(id).orElse(null);
        boolean disabled =
                state.filter(fact -> "SubjectDisabled".equals(fact.type())).isPresent();
        SubjectState target = disabled ? SubjectState.DISABLED : SubjectState.LOCKED;
        if (subject == null
                || subject.state() == SubjectState.PENDING
                || subject.state() == SubjectState.EXPIRED
                || subject.state() == SubjectState.DISABLED
                || subject.state() == target) {
            return false;
        }
        long version = subjects.change(id, target);
        records.factBy(
                "SYSTEM",
                "identity",
                SYSTEM,
                held.security(),
                disabled ? "SubjectDisabled" : "SubjectLocked",
                id,
                version,
                Map.of("reason", "RESTORE_IMPORT"));
        return true;
    }

    /** A fact of before this epoch that the restored store does not hold. */
    private static boolean lost(SubjectSecuritySource.Fact fact, Journal.Epochs held) {
        return fact.epoch() < held.security() && fact.position() > held.restoredPosition();
    }
}
