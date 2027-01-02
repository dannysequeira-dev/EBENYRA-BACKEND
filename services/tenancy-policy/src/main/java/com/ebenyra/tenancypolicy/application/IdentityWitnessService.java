package com.ebenyra.tenancypolicy.application;

import com.ebenyra.common.application.ports.UnitOfWork;
import com.ebenyra.common.domain.exceptions.ErrorKind;
import com.ebenyra.common.domain.exceptions.Problem;
import com.ebenyra.tenancypolicy.application.port.AuthorityKeys;
import com.ebenyra.tenancypolicy.application.port.IdentitySource;
import com.ebenyra.tenancypolicy.application.port.IdentityWitness;
import com.ebenyra.tenancypolicy.application.port.TransactionContext;
import com.ebenyra.tenancypolicy.domain.ClearingStatement;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * S01 witnesses the security chain of S02 (ADR-032). A history that differs, or that no longer has a number that was
 * seen, twice in a row, raises a persisted flag, and S01 stops answering directory questions, without which S02 denies
 * every operation on a book. An S02 that does not answer raises nothing. The alarm ends by a declared recovery, which is
 * a higher epoch of S02 at or above the floor of S01, or by a statement of both authority keys that proves it false.
 */
public class IdentityWitnessService {

    private static final Logger LOG = LoggerFactory.getLogger(IdentityWitnessService.class);
    private static final int STRIKES = 2;
    private static final int PAGES = 20;
    private static final Duration STATEMENT_LIFE = Duration.ofHours(24);

    private final UnitOfWork transaction;
    private final IdentitySource source;
    private final IdentityWitness witness;

    private final TransactionContext context;
    private final Declaration declaration;
    private final AuthorityKeys keys;
    private final Clock clock;

    /** What this deployment states of itself; without an environment and a deployment nothing is cleared. */
    public record Declaration(long epochFloor, String environment, String deployment) {}

    public IdentityWitnessService(
            UnitOfWork transaction,
            IdentitySource source,
            IdentityWitness witness,
            TransactionContext context,
            Declaration declaration,
            AuthorityKeys keys,
            Clock clock) {
        this.transaction = transaction;
        this.source = source;
        this.witness = witness;
        this.context = context;
        this.declaration = declaration;
        this.keys = keys;
        this.clock = clock;
    }

    private static final int SUBJECTS = 500;

    /**
     * What S02 imports after a restore. It is answered also while the alarm is raised: it is the copy that was taken
     * before, and a restore needs it.
     *
     * @param next the subject to read after, or null when this page is the last
     * @param keys the latest tenant recovery keys and the marks, on the first page only
     * @param witness how far this copy reaches; S02 waits when it ends before its backup does
     */
    public record SubjectSecurity(
            List<IdentityWitness.Copied> facts,
            UUID next,
            List<IdentityWitness.Witnessed> keys,
            List<UUID> marks,
            Witness witness) {
        public SubjectSecurity {
            facts = List.copyOf(facts);
            keys = List.copyOf(keys);
            marks = List.copyOf(marks);
        }
    }

    public record Witness(
            long epoch, long number, long factsEpoch, long factsPosition, Instant copiedAt, boolean alarm) {}

    public SubjectSecurity subjectSecurity(Workload caller, UUID after) {
        caller.require("tenancy:subject-security.read");
        return transaction.call(() -> {
            context.platform();
            List<IdentityWitness.Copied> facts = witness.copies(after == null ? new UUID(0, 0) : after, SUBJECTS);
            List<UUID> subjects = facts.stream()
                    .map(IdentityWitness.Copied::subjectId)
                    .distinct()
                    .toList();
            return new SubjectSecurity(
                    facts,
                    subjects.size() < SUBJECTS ? null : subjects.getLast(),
                    after == null ? witness.witnessedKeys() : List.of(),
                    after == null ? witness.witnessedMarks() : List.of(),
                    reach());
        });
    }

    private Witness reach() {
        IdentityWitness.State state = witness.state();
        return new Witness(
                state.epoch(),
                state.number(),
                state.factsEpoch(),
                state.factsAfter(),
                witness.copiedAt(),
                state.flagged());
    }

    /** For the metric: whether the history of S02 differs from what was witnessed. */
    public boolean alarmRaised() {
        return transaction.readOnly(() -> witness.state().flagged());
    }

    /** Refuses while the alarm is raised. */
    static void requireNoAlarm(IdentityWitness witness) {
        if (witness.state().flagged()) {
            throw new Problem(
                    ErrorKind.UNAVAILABLE,
                    "IDENTITY_HISTORY_ALARM",
                    "The history of the identity service differs from what was witnessed",
                    false);
        }
    }

    public void poll() {
        IdentityWitness.State before = transaction.readOnly(witness::state);
        IdentitySource.Chain chain = source.chain(before.number());
        boolean agrees = transaction.call(() -> judge(before.number(), chain));
        if (agrees) {
            copy();
        }
    }

    /**
     * Clears an alarm that is proven false: the statement names what was witnessed, and S02 reads at that number the
     * digest that was stored.
     */
    public void lift(String statement, String first, String second) {
        IdentityWitness.State seen = transaction.readOnly(witness::state);
        ClearingStatement named = ClearingStatement.parse(statement)
                .filter(found -> stands(found, seen) && keys.signed(statement, first, second))
                .orElseThrow(IdentityWitnessService::refused);
        IdentitySource.Chain chain = source.chain(seen.number());
        if (chain.epoch() < seen.epoch() || !seen.digest().equals(chain.digestAt())) {
            throw refused();
        }
        transaction.run(() -> {
            IdentityWitness.State now = witness.lock();
            if (!stands(named, now) || !witness.dismiss(named.id())) {
                throw refused();
            }
        });
        LOG.warn("The alarm of the identity witness was cleared by a statement of the authority keys");
    }

    private boolean stands(ClearingStatement named, IdentityWitness.State state) {
        Instant now = clock.instant();
        return state.flagged()
                && !declaration.environment().isBlank()
                && !declaration.deployment().isBlank()
                && ClearingStatement.PURPOSE.equals(named.purpose())
                && declaration.environment().equals(named.environment())
                && declaration.deployment().equals(named.deployment())
                && "identity".equals(named.peer())
                && named.epoch() == state.epoch()
                && named.number() == state.number()
                && named.digest().equals(state.digest())
                && named.expires().isAfter(now)
                && !named.expires().isAfter(now.plus(STATEMENT_LIFE));
    }

    private static Problem refused() {
        return Problem.conflict("STATEMENT_REFUSED", "The statement does not clear the alarm");
    }

    private boolean judge(long asked, IdentitySource.Chain chain) {
        IdentityWitness.State state = witness.lock();
        if (state.number() != asked) {
            return false;
        }
        if (state.number() > 0 && chain.epoch() > state.epoch() && chain.epoch() >= declaration.epochFloor()) {
            witness.anchor(chain.epoch(), chain.number(), chain.number() > 0 ? chain.digest() : "");
            LOG.warn("The identity service declared a recovery: its new history is witnessed from here");
            return true;
        }
        if (state.flagged()) {
            return false;
        }
        boolean agrees = state.number() == 0
                || (chain.epoch() >= state.epoch()
                        && chain.number() >= state.number()
                        && state.digest().equals(chain.digestAt()));
        if (!agrees) {
            int strikes = state.strikes() + 1;
            boolean flag = strikes >= STRIKES;
            witness.differed(strikes, flag);
            if (flag) {
                LOG.error("The history of the identity service differs from what was witnessed");
            }
            return false;
        }
        if (chain.number() > 0) {
            witness.seen(chain.epoch(), chain.number(), chain.digest());
        }
        return true;
    }

    private void copy() {
        boolean caughtUp = false;
        for (int page = 0; page < PAGES; page++) {
            IdentityWitness.State state = transaction.readOnly(witness::state);
            IdentitySource.Facts facts =
                    source.staffSecurity(state.factsEpoch() == 0 ? null : state.factsEpoch(), state.factsAfter());
            if (facts == null) {
                // Another epoch: read it from its start, the copy of the earlier one stays.
                transaction.run(() -> witness.facts(new IdentitySource.Facts(0, 0, List.of())));
                continue;
            }
            transaction.run(() -> witness.facts(facts));
            if (facts.nextAfter() == state.factsAfter()) {
                caughtUp = true;
                break;
            }
        }
        IdentitySource.Recovery recovery = source.tenantRecovery();
        boolean complete = caughtUp;
        transaction.run(() -> {
            context.platform();
            witness.recovery(recovery);
            if (complete) {
                witness.caughtUp();
            }
        });
    }
}
