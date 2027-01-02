package com.ebenyra.tenancypolicy.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.ebenyra.common.application.ports.UnitOfWork;
import com.ebenyra.common.domain.exceptions.Problem;
import com.ebenyra.tenancypolicy.application.port.AuthorityKeys;
import com.ebenyra.tenancypolicy.application.port.IdentitySource;
import com.ebenyra.tenancypolicy.application.port.IdentityWitness;
import com.ebenyra.tenancypolicy.application.port.TransactionContext;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.function.Supplier;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** ADR-032: S01 raises its alarm when the history of S02 differs twice in a row, and never for silence. */
class IdentityWitnessServiceTest {

    private static final String SEEN = "a".repeat(64);
    private static final Instant NOW = Instant.parse("2027-01-01T12:00:00Z");

    private final IdentitySource source = mock(IdentitySource.class);
    private final Kept witness = new Kept();
    private IdentityWitnessService service;
    private final AuthorityKeys keys = (statement, first, second) -> "one".equals(first) && "two".equals(second);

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
        service = new IdentityWitnessService(
                transaction,
                source,
                witness,
                mock(TransactionContext.class),
                new IdentityWitnessService.Declaration(2, "test", "unit"),
                keys,
                Clock.fixed(NOW, ZoneOffset.UTC));
    }

    private void answers(long asked, long epoch, long number, String digestAt) {
        when(source.chain(asked)).thenReturn(new IdentitySource.Chain(epoch, number, "b".repeat(64), digestAt));
    }

    /** What the import of S02 judges: nothing was copied until a copy reached the end. */
    @Test
    void theCopySaysHowFarItReaches() {
        Workload identity = new Workload("identity", Set.of("tenancy:subject-security.read"), Set.of());
        assertThat(service.subjectSecurity(identity, null).witness().copiedAt()).isNull();

        witness.state = new IdentityWitness.State(1, 5, SEEN, 0, false, 1, 0);
        answers(5, 1, 7, SEEN);
        service.poll();

        var reach = service.subjectSecurity(identity, null).witness();
        assertThat(reach.number()).isEqualTo(7);
        assertThat(reach.copiedAt()).isEqualTo(NOW);
        assertThat(reach.alarm()).isFalse();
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

    @Test
    void aDeclaredRecoveryIsAnAnchorAndALowerFloorIsNot() {
        witness.state = new IdentityWitness.State(1, 5, SEEN, 2, true, 1, 0);
        answers(5, 2, 3, "");

        service.poll();

        assertThat(witness.state.flagged()).isFalse();
        assertThat(witness.state.epoch()).isEqualTo(2);
        assertThat(witness.state.number()).isEqualTo(3);

        // The floor of S01 is 2: a higher epoch below it is no declaration.
        witness.state = new IdentityWitness.State(0, 5, SEEN, 0, false, 0, 0);
        answers(5, 1, 3, "");
        service.poll();

        assertThat(witness.state.number()).isEqualTo(5);
        assertThat(witness.state.strikes()).isOne();
    }

    private static String statement(long epoch, long number, String digest, Instant expires, UUID id) {
        return "purpose=CLEAR_ROLLBACK_ALARM\nenvironment=test\ndeployment=unit\npeer=identity\nepoch=" + epoch
                + "\nnumber=" + number + "\ndigest=" + digest + "\nid=" + id + "\nexpires=" + expires;
    }

    @Test
    void aStatementClearsAFalseAlarmOnceAndOnlyWhenTheHistoryIsIntact() {
        IdentityWitness.State flagged = new IdentityWitness.State(2, 5, SEEN, 2, true, 2, 0);
        witness.state = flagged;
        Instant soon = NOW.plusSeconds(600);
        UUID id = UUID.randomUUID();
        String good = statement(2, 5, SEEN, soon, id);
        answers(5, 2, 9, SEEN);

        for (String wrong : List.of(
                statement(1, 5, SEEN, soon, id),
                statement(2, 4, SEEN, soon, id),
                statement(2, 5, "c".repeat(64), soon, id),
                statement(2, 5, SEEN, NOW.minusSeconds(1), id),
                statement(2, 5, SEEN, NOW.plusSeconds(90_000), id),
                good + "\nextra=1")) {
            assertThatThrownBy(() -> service.lift(wrong, "one", "two")).isInstanceOf(Problem.class);
        }
        assertThatThrownBy(() -> service.lift(good, "one", "one")).isInstanceOf(Problem.class);
        answers(5, 2, 9, "c".repeat(64));
        assertThatThrownBy(() -> service.lift(good, "one", "two")).isInstanceOf(Problem.class);
        assertThat(witness.state.flagged()).isTrue();

        answers(5, 2, 9, SEEN);
        service.lift(good, "one", "two");
        assertThat(witness.state.flagged()).isFalse();

        witness.state = flagged;
        assertThatThrownBy(() -> service.lift(good, "one", "two")).isInstanceOf(Problem.class);
    }

    private static final class Kept implements IdentityWitness {
        private State state = new State(0, 0, "", 0, false, 0, 0);
        private final Set<UUID> used = new HashSet<>();
        private Instant copied;

        @Override
        public void caughtUp() {
            copied = NOW;
        }

        @Override
        public Instant copiedAt() {
            return copied;
        }

        @Override
        public void anchor(long epoch, long number, String digest) {
            state = new State(epoch, number, digest, 0, false, state.factsEpoch(), state.factsAfter());
        }

        @Override
        public boolean dismiss(UUID statementId) {
            if (!used.add(statementId)) {
                return false;
            }
            anchor(state.epoch(), state.number(), state.digest());
            return true;
        }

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

        @Override
        public List<Copied> copies(UUID after, int subjects) {
            return List.of();
        }

        @Override
        public List<Witnessed> witnessedKeys() {
            return List.of();
        }

        @Override
        public List<UUID> witnessedMarks() {
            return List.of();
        }
    }
}
