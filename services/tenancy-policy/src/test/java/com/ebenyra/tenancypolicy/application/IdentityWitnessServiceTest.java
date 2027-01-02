package com.ebenyra.tenancypolicy.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.ebenyra.common.application.ports.UnitOfWork;
import com.ebenyra.common.domain.exceptions.Problem;
import com.ebenyra.tenancypolicy.application.port.IdentitySource;
import com.ebenyra.tenancypolicy.application.port.IdentityWitness;
import com.ebenyra.tenancypolicy.application.port.TransactionContext;
import java.util.List;
import java.util.function.Supplier;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** ADR-032: S01 raises its alarm when the history of S02 differs twice in a row, and never for silence. */
class IdentityWitnessServiceTest {

    private static final String SEEN = "a".repeat(64);

    private final IdentitySource source = mock(IdentitySource.class);
    private final Kept witness = new Kept();
    private IdentityWitnessService service;

    @BeforeEach
    void open() {
        UnitOfWork transaction = mock(UnitOfWork.class);
        when(transaction.readOnly(any())).thenAnswer(call -> ((Supplier<?>) call.getArgument(0)).get());
        when(transaction.call(any())).thenAnswer(call -> ((Supplier<?>) call.getArgument(0)).get());
        org.mockito.Mockito.doAnswer(call -> {
                    ((Runnable) call.getArgument(0)).run();
                    return null;
                })
                .when(transaction)
                .run(any());
        when(source.staffSecurity(any(), org.mockito.ArgumentMatchers.anyLong()))
                .thenReturn(new IdentitySource.Facts(1, 0, List.of()));
        when(source.tenantRecovery()).thenReturn(new IdentitySource.Recovery(List.of(), List.of()));
        service = new IdentityWitnessService(transaction, source, witness, mock(TransactionContext.class));
    }

    private void answers(long asked, long epoch, long number, String digestAt) {
        when(source.chain(asked)).thenReturn(new IdentitySource.Chain(epoch, number, "b".repeat(64), digestAt));
    }

    @Test
    void anExtendedHistoryIsAdopted() {
        witness.state = new IdentityWitness.State(1, 5, SEEN, 1, false, 1, 0);
        answers(5, 1, 7, SEEN);

        service.poll();

        assertThat(witness.state.number()).isEqualTo(7);
        assertThat(witness.state.strikes()).isZero();
    }

    @Test
    void aHistoryThatDiffersTwiceRaisesTheAlarmAndDirectoryQuestionsAreRefused() {
        witness.state = new IdentityWitness.State(1, 5, SEEN, 0, false, 1, 0);
        answers(5, 1, 9, "c".repeat(64));

        service.poll();
        assertThat(witness.state.flagged()).isFalse();
        IdentityWitnessService.requireNoAlarm(witness);
        service.poll();

        assertThat(witness.state.flagged()).isTrue();
        assertThatThrownBy(() -> IdentityWitnessService.requireNoAlarm(witness)).isInstanceOf(Problem.class);
    }

    @Test
    void aShorterHistoryOrAnEarlierEpochCountsAndSilenceDoesNot() {
        witness.state = new IdentityWitness.State(2, 5, SEEN, 0, false, 2, 0);
        when(source.chain(5)).thenThrow(new IllegalStateException("no answer"));
        assertThatThrownBy(service::poll).isInstanceOf(IllegalStateException.class);
        assertThat(witness.state.strikes()).isZero();

        org.mockito.Mockito.reset(source);
        answers(5, 2, 3, "");
        service.poll();
        answers(5, 1, 9, SEEN);
        service.poll();

        assertThat(witness.state.flagged()).isTrue();
    }

    private static final class Kept implements IdentityWitness {
        private State state = new State(0, 0, "", 0, false, 0, 0);

        @Override
        public State state() {
            return state;
        }

        @Override
        public State lock() {
            return state;
        }

        @Override
        public void seen(long epoch, long number, String digest) {
            state = new State(epoch, number, digest, 0, state.flagged(), state.factsEpoch(), state.factsAfter());
        }

        @Override
        public void differed(int strikes, boolean flag) {
            state = new State(
                    state.epoch(),
                    state.number(),
                    state.digest(),
                    strikes,
                    flag,
                    state.factsEpoch(),
                    state.factsAfter());
        }

        @Override
        public void facts(IdentitySource.Facts page) {
            // Nothing of the copy is asserted here.
        }

        @Override
        public void recovery(IdentitySource.Recovery recovery) {
            // Nothing of the copy is asserted here.
        }
    }
}
