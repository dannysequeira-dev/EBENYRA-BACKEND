package com.ebenyra.tenancypolicy.application;

import com.ebenyra.common.application.ports.UnitOfWork;
import com.ebenyra.common.domain.exceptions.ErrorKind;
import com.ebenyra.common.domain.exceptions.Problem;
import com.ebenyra.tenancypolicy.application.port.IdentitySource;
import com.ebenyra.tenancypolicy.application.port.IdentityWitness;
import com.ebenyra.tenancypolicy.application.port.TransactionContext;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * S01 witnesses the security chain of S02 (ADR-032). A history that differs, or that no longer has a number that was
 * seen, twice in a row, raises a persisted flag, and S01 stops answering directory questions, without which S02 denies
 * every operation on a book. An S02 that does not answer raises nothing.
 */
public class IdentityWitnessService {

    private static final Logger LOG = LoggerFactory.getLogger(IdentityWitnessService.class);
    private static final int STRIKES = 2;
    private static final int PAGES = 20;

    private final UnitOfWork transaction;
    private final IdentitySource source;
    private final IdentityWitness witness;

    private final TransactionContext context;

    public IdentityWitnessService(
            UnitOfWork transaction, IdentitySource source, IdentityWitness witness, TransactionContext context) {
        this.context = context;
        this.transaction = transaction;
        this.source = source;
        this.witness = witness;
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

    private boolean judge(long asked, IdentitySource.Chain chain) {
        IdentityWitness.State state = witness.lock();
        if (state.flagged() || state.number() != asked) {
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
        for (int page = 0; page < PAGES; page++) {
            IdentityWitness.State state = transaction.readOnly(witness::state);
            IdentitySource.Facts facts =
                    source.staffSecurity(state.factsEpoch() == 0 ? null : state.factsEpoch(), state.factsAfter());
            if (facts == null) {
                // Another epoch: read it from its start, the copy of the earlier one stays.
                transaction.run(() -> witness.facts(new IdentitySource.Facts(0, 0, java.util.List.of())));
                continue;
            }
            transaction.run(() -> witness.facts(facts));
            if (facts.nextAfter() == state.factsAfter()) {
                break;
            }
        }
        IdentitySource.Recovery recovery = source.tenantRecovery();
        transaction.run(() -> {
            context.platform();
            witness.recovery(recovery);
        });
    }
}
