package com.ebenyra.identity.application;

import com.ebenyra.common.application.ports.UnitOfWork;
import com.ebenyra.common.domain.exceptions.Problem;
import com.ebenyra.identity.application.port.Governance;
import com.ebenyra.identity.application.port.Journal;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * What S02 tells the services that witness it (T309): the security chain, the security facts of subjects (staff for S01,
 * players for S03) and what of the tenant recovery a restore of S02 must not revive or forget.
 */
public class SecurityFeeds {

    private static final Set<String> SUBJECT_SECURITY =
            Set.of("SubjectLocked", "SubjectUnlocked", "SubjectDisabled", "SubjectEnabled", "CredentialChanged");
    private static final int PAGE = 500;

    private final UnitOfWork transaction;
    private final EpochGate epochs;
    private final Journal journal;
    private final Governance governance;

    public SecurityFeeds(UnitOfWork transaction, EpochGate epochs, Journal journal, Governance governance) {
        this.transaction = transaction;
        this.epochs = epochs;
        this.journal = journal;
        this.governance = governance;
    }

    /** @param digestAt empty when S02 does not know the number that was asked about */
    public record Chain(long epoch, long number, String digest, String digestAt) {}

    public record SubjectFact(long position, String subjectId, String type, String occurredAt) {}

    public record SubjectPage(long epoch, long nextAfter, List<SubjectFact> facts) {
        public SubjectPage {
            facts = List.copyOf(facts);
        }
    }

    public Chain chain(long number) {
        epochs.requireOpen();
        // Facts of before the chain existed are chained on the first question.
        transaction.run(journal::seal);
        return transaction.snapshot(() -> {
            long head = journal.chainHead();
            return new Chain(
                    journal.epochs().security(),
                    head,
                    journal.chainDigest(head).orElse(""),
                    journal.chainDigest(number).orElse(""));
        });
    }

    public SubjectPage staffSecurity(Long epoch, long after) {
        return security(epoch, after, false);
    }

    /** The same facts of players, for S03. */
    public SubjectPage playerSecurity(Long epoch, long after) {
        return security(epoch, after, true);
    }

    private SubjectPage security(Long epoch, long after, boolean players) {
        epochs.requireOpen();
        return transaction.readOnly(() -> {
            long current = journal.epochs().security();
            if (after < 0 || (epoch == null ? after != 0 : epoch != current)) {
                throw Problem.conflict("POSITION_EXPIRED", "The position is of another epoch; start at 0");
            }
            List<Journal.Stored> read = journal.factsAfter(after, PAGE);
            long next = read.isEmpty() ? after : read.getLast().position();
            return new SubjectPage(
                    current,
                    next,
                    read.stream()
                            // Players belong to a tenant; a fact of staff names none.
                            .filter(fact ->
                                    SUBJECT_SECURITY.contains(fact.type()) && (fact.tenantId() != null) == players)
                            .map(fact -> new SubjectFact(
                                    fact.position(),
                                    fact.aggregateId().toString(),
                                    fact.type(),
                                    fact.occurredAt().toString()))
                            .toList());
        });
    }

    public Map<String, Object> tenantRecovery() {
        epochs.requireOpen();
        return transaction.snapshot(() -> Map.of("keys", governance.recoveryKeys(), "marks", governance.marks()));
    }
}
