package com.ebenyra.infrastructure.recoveryadmission;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.ebenyra.common.application.ports.AdmissionMode;
import com.ebenyra.common.domain.exceptions.Problem;
import com.ebenyra.common.recoverytrust.LeaseStatement;
import com.ebenyra.common.recoverytrust.OpeningFixture;
import com.ebenyra.common.recoverytrust.ReopeningVerifier;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Base64;
import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.BiFunction;
import org.junit.jupiter.api.Test;

/** The lease that a service holds: from when it counts, and every way it is refused. */
class FenceMonitorTest {

    private static final long SECOND = 1_000_000_000L;

    private final OpeningFixture fixture = new OpeningFixture();
    private final AtomicLong clock = new AtomicLong(1_000 * SECOND);
    private final AtomicLong counter = new AtomicLong();
    private GateView.State gate = new GateView.State(0, "FENCED", 0);
    private BiFunction<String, GateView.State, LeaseSource.Answer> answers;
    private boolean unanswered;
    private boolean regression;
    private long slowAnswer;

    private LeaseSource.Answer signed(
            LeaseStatement statement, com.ebenyra.common.recoverytrust.ReopeningVerifier.Proof proof) {
        return new LeaseSource.Answer(
                Base64.getEncoder().encodeToString(statement.bytes()), fixture.state.sign(statement.bytes()), proof);
    }

    private FenceProperties properties(long floor, boolean legacy, Duration maxTtl) {
        return new FenceProperties(
                OpeningFixture.ENVIRONMENT,
                OpeningFixture.DEPLOYMENT,
                "wallet",
                URI.create("http://control.invalid"),
                "token",
                fixture.state.publicKey(),
                floor,
                Set.of(fixture.technicalRoot.fingerprint()),
                Set.of(fixture.financialRoot.fingerprint()),
                1,
                legacy,
                maxTtl,
                null,
                null);
    }

    private FenceMonitor monitor(long floor, boolean legacy) {
        LeaseSource source = (challenge, reported) -> {
            if (unanswered) {
                throw new Problem(
                        com.ebenyra.common.domain.exceptions.ErrorKind.UNAVAILABLE,
                        "RECOVERY_FENCE_UNAVAILABLE",
                        "down",
                        true);
            }
            if (regression) {
                throw new Problem(
                        com.ebenyra.common.domain.exceptions.ErrorKind.CONFLICT,
                        LeaseSource.WATERMARK_REGRESSION,
                        "behind the floor",
                        false);
            }
            clock.addAndGet(slowAnswer);
            return answers.apply(challenge, reported);
        };
        return new FenceMonitor(
                properties(floor, legacy, Duration.ofSeconds(10)),
                source,
                () -> gate,
                clock::get,
                () -> String.format("%032x", counter.incrementAndGet()));
    }

    private FenceMonitor monitor() {
        return monitor(0, false);
    }

    private void answerWith(long epoch, String phase) {
        answers = (challenge, reported) -> signed(fixture.plain(challenge, epoch, phase), null);
    }

    private void answerOpen() {
        answers = (challenge, reported) -> signed(fixture.openLease(challenge), fixture.proof());
    }

    private static void assertCode(Runnable action, String code) {
        assertThatThrownBy(action::run)
                .isInstanceOfSatisfying(
                        Problem.class, problem -> assertThat(problem.code()).isEqualTo(code));
    }

    @Test
    void anOpenEpochWithAVerifiedOpeningAdmitsRegularWork() {
        FenceMonitor monitor = monitor();
        gate = new GateView.State(1, "OPEN", 5);
        answerOpen();

        assertThat(monitor.refresh()).isTrue();

        assertThat(monitor.admit(AdmissionMode.REGULAR).epoch()).isEqualTo(1);
    }

    @Test
    void expiredLeaseFencesFromSendTime() {
        FenceMonitor monitor = monitor();
        answerWith(1, "FENCED");
        // The answer takes 6 seconds, which count against the lease: it was sent at the start.
        slowAnswer = 6 * SECOND;

        assertThat(monitor.refresh()).isTrue();
        assertThat(monitor.lease()).isPresent();
        clock.addAndGet(3 * SECOND);
        assertThat(monitor.lease()).isPresent();
        clock.addAndGet(SECOND + 1);
        assertThat(monitor.lease()).isEmpty();
        assertCode(() -> monitor.admit(AdmissionMode.RECORD), "RECOVERY_FENCE_UNAVAILABLE");
    }

    @Test
    void theStatedTimeIsCappedByTheConfiguredMaximum() {
        LeaseSource source = (challenge, reported) -> signed(
                new LeaseStatement(
                        OpeningFixture.ENVIRONMENT,
                        OpeningFixture.DEPLOYMENT,
                        "wallet",
                        challenge,
                        "2020-06-01T12:00:00.000Z",
                        600_000,
                        1,
                        "FENCED",
                        false,
                        fixture.incident,
                        0,
                        "9:" + "c".repeat(64),
                        1,
                        "-",
                        "-",
                        0,
                        1,
                        0),
                null);
        FenceMonitor monitor = new FenceMonitor(
                properties(0, false, Duration.ofSeconds(10)),
                source,
                () -> gate,
                clock::get,
                () -> String.format("%032x", counter.incrementAndGet()));

        assertThat(monitor.refresh()).isTrue();
        clock.addAndGet(10 * SECOND + 1);

        assertThat(monitor.lease()).isEmpty();
    }

    @Test
    void anAnswerThatDoesNotComeLeavesTheLeaseToRunOut() {
        FenceMonitor monitor = monitor();
        answerWith(1, "FENCED");
        assertThat(monitor.refresh()).isTrue();

        unanswered = true;
        assertThat(monitor.refresh()).isFalse();
        assertThat(monitor.lease()).isPresent();
        clock.addAndGet(10 * SECOND + 1);
        assertThat(monitor.lease()).isEmpty();
    }

    @Test
    void unverifiableStateFences() {
        FenceMonitor monitor = monitor();
        answerWith(1, "FENCED");
        assertThat(monitor.refresh()).isTrue();

        // Signed by another key.
        answers = (challenge, reported) -> {
            LeaseStatement statement = fixture.plain(challenge, 1, "FENCED");
            return new LeaseSource.Answer(
                    Base64.getEncoder().encodeToString(statement.bytes()), fixture.alice.sign(statement.bytes()), null);
        };
        assertThat(monitor.refresh()).isFalse();
        assertThat(monitor.lease()).isEmpty();

        // The answer to another challenge.
        answerWith(1, "FENCED");
        assertThat(monitor.refresh()).isTrue();
        String old = "b".repeat(32);
        answers = (challenge, reported) -> signed(fixture.plain(old, 1, "FENCED"), null);
        assertThat(monitor.refresh()).isFalse();
        assertThat(monitor.lease()).isEmpty();

        // A statement that is not canonical, and one with a phase that is not known.
        answers = (challenge, reported) -> new LeaseSource.Answer(
                Base64.getEncoder().encodeToString("nonsense\n".getBytes(StandardCharsets.UTF_8)),
                fixture.state.sign("nonsense\n".getBytes(StandardCharsets.UTF_8)),
                null);
        assertThat(monitor.refresh()).isFalse();
        answerWith(1, "SOMETHING");
        assertThat(monitor.refresh()).isFalse();
        assertThat(monitor.lease()).isEmpty();
    }

    @Test
    void controlPlaneBehindGateFences() {
        FenceMonitor monitor = monitor();
        answerWith(2, "FENCED");
        gate = new GateView.State(2, "FENCED", 0);
        assertThat(monitor.refresh()).isTrue();

        // The gate of this service is ahead of the state that the control plane gives.
        gate = new GateView.State(3, "FENCED", 0);
        assertThat(monitor.refresh()).isFalse();
        assertThat(monitor.lease()).isEmpty();
    }

    @Test
    void aStateBelowTheConfiguredFloorOrAnEarlierEpochIsRefused() {
        FenceMonitor floor = monitor(2, false);
        answerWith(1, "FENCED");
        assertThat(floor.refresh()).isFalse();

        FenceMonitor regress = monitor();
        answerWith(2, "FENCED");
        assertThat(regress.refresh()).isTrue();
        answerWith(1, "FENCED");
        assertThat(regress.refresh()).isFalse();
        assertThat(regress.lease()).isEmpty();
    }

    @Test
    void anOpenStateWithoutAVerifiedOpeningFences() {
        FenceMonitor monitor = monitor();
        gate = new GateView.State(1, "OPEN", 0);
        answers = (challenge, reported) -> signed(fixture.openLease(challenge), null);
        assertThat(monitor.refresh()).isFalse();

        // The proof is for other approvals than those that the state names.
        fixture.authorizationOverride = "f".repeat(64);
        answerOpen();
        assertThat(monitor.refresh()).isFalse();
        assertThat(monitor.lease()).isEmpty();
    }

    @Test
    void anOpenStateOfEpochZeroIsRefused() {
        FenceMonitor monitor = monitor();
        answerWith(0, "OPEN");
        assertThat(monitor.refresh()).isFalse();
    }

    @Test
    void theStateBeforeTheFirstEpochIsAcceptedOnlyIfConfigured() {
        answerWith(0, "LEGACY");
        assertThat(monitor(0, false).refresh()).isFalse();

        FenceMonitor allowed = monitor(0, true);
        assertThat(allowed.refresh()).isTrue();
        assertThat(allowed.admit(AdmissionMode.INTAKE).epoch()).isZero();
    }

    @Test
    void theStateBeforeTheFirstEpochIsNeverAcceptedOnceAnEpochFromOneIsKnown() {
        answerWith(0, "LEGACY");
        // The gate of this service shows epoch 1.
        gate = new GateView.State(1, "FENCED", 0);
        assertThat(monitor(0, true).refresh()).isFalse();
        // The configured floor shows epoch 1.
        gate = new GateView.State(0, "FENCED", 0);
        assertThat(monitor(1, true).refresh()).isFalse();
        // A lease of epoch 1 was held, and the control plane then states the legacy phase again.
        FenceMonitor held = monitor(0, true);
        answerWith(1, "FENCED");
        assertThat(held.refresh()).isTrue();
        answerWith(0, "LEGACY");
        assertThat(held.refresh()).isFalse();
        assertThat(held.lease()).isEmpty();
    }

    @Test
    void thePhaseDecidesWhichModesAreAdmitted() {
        FenceMonitor monitor = monitor();
        answerWith(1, "FENCED");
        monitor.refresh();
        assertCode(() -> monitor.admit(AdmissionMode.REGULAR), "RECOVERY_IN_PROGRESS");
        assertCode(() -> monitor.admit(AdmissionMode.REASSERT), "RECOVERY_IN_PROGRESS");
        assertCode(() -> monitor.admit(AdmissionMode.RESOLVE), "RECOVERY_IN_PROGRESS");
        assertCode(() -> monitor.admit(AdmissionMode.QUARANTINE), "RECOVERY_IN_PROGRESS");
        assertThat(monitor.admit(AdmissionMode.RECORD)).isNotNull();
        assertThat(monitor.admit(AdmissionMode.FREEZE)).isNotNull();
        assertThat(monitor.admit(AdmissionMode.RECONCILE)).isNotNull();

        answerWith(1, "REASSERTING");
        monitor.refresh();
        assertThat(monitor.admit(AdmissionMode.REASSERT)).isNotNull();
        assertThat(monitor.admit(AdmissionMode.RESOLVE)).isNotNull();
        assertCode(() -> monitor.admit(AdmissionMode.REGULAR), "RECOVERY_IN_PROGRESS");
        assertCode(() -> monitor.admit(AdmissionMode.INTAKE), "RECOVERY_IN_PROGRESS");

        answerWith(1, "RECONCILING");
        monitor.refresh();
        assertThat(monitor.admit(AdmissionMode.QUARANTINE)).isNotNull();
        assertCode(() -> monitor.admit(AdmissionMode.REASSERT), "RECOVERY_IN_PROGRESS");
        assertCode(() -> monitor.admit(AdmissionMode.RESOLVE), "RECOVERY_IN_PROGRESS");
    }

    @Test
    void theMetricsShowTheEpochThePhaseTheAgeOfTheLeaseAndEveryRefusal() {
        io.micrometer.core.instrument.simple.SimpleMeterRegistry registry =
                new io.micrometer.core.instrument.simple.SimpleMeterRegistry();
        FenceMonitor monitor = monitor();
        new FenceMetrics(monitor).bindTo(registry);
        assertThat(registry.get("ebenyra.recovery.epoch").gauge().value()).isEqualTo(-1.0);
        assertThat(registry.get("ebenyra.recovery.lease.age").gauge().value()).isEqualTo(-1.0);
        assertCode(() -> monitor.admit(AdmissionMode.REGULAR), "RECOVERY_FENCE_UNAVAILABLE");

        answerWith(3, "FENCED");
        monitor.refresh();
        clock.addAndGet(2 * SECOND);

        assertThat(registry.get("ebenyra.recovery.epoch").gauge().value()).isEqualTo(3.0);
        assertThat(registry.get("ebenyra.recovery.phase")
                        .tag("phase", "FENCED")
                        .gauge()
                        .value())
                .isEqualTo(1.0);
        assertThat(registry.get("ebenyra.recovery.phase")
                        .tag("phase", "OPEN")
                        .gauge()
                        .value())
                .isZero();
        assertThat(registry.get("ebenyra.recovery.lease.age").gauge().value()).isEqualTo(2.0);
        assertCode(() -> monitor.admit(AdmissionMode.REGULAR), "RECOVERY_IN_PROGRESS");
        assertThat(registry.get("ebenyra.recovery.refusals")
                        .tag("reason", "RECOVERY_IN_PROGRESS")
                        .counter()
                        .count())
                .isEqualTo(1.0);
        assertThat(registry.get("ebenyra.recovery.refusals")
                        .tag("reason", "RECOVERY_FENCE_UNAVAILABLE")
                        .counter()
                        .count())
                .isEqualTo(1.0);
        // A lease that has run out still shows its age, which keeps growing while the control plane is silent.
        clock.addAndGet(60 * SECOND);
        assertThat(registry.get("ebenyra.recovery.epoch").gauge().value()).isEqualTo(-1.0);
        assertThat(registry.get("ebenyra.recovery.lease.age").gauge().value()).isEqualTo(62.0);
    }

    @Test
    void intakeNeedsTheSignedIntakeFlag() {
        FenceMonitor monitor = monitor();
        gate = new GateView.State(1, "OPEN", 0);
        // An open epoch whose intake is still closed.
        answers = (challenge, reported) -> {
            LeaseStatement open = fixture.openLease(challenge);
            LeaseStatement closed = new LeaseStatement(
                    open.environment(),
                    open.deployment(),
                    open.service(),
                    open.challenge(),
                    open.issuedAt(),
                    open.leaseTtlMillis(),
                    open.epoch(),
                    open.phase(),
                    false,
                    open.incident(),
                    open.checkpointSequence(),
                    open.controlHead(),
                    open.trustVersion(),
                    open.authorization(),
                    open.reopenedAt(),
                    open.reopenedLogSequence(),
                    open.watermarkEpoch(),
                    open.watermarkFloor());
            return signed(closed, fixture.proof());
        };
        assertThat(monitor.refresh()).isTrue();

        assertThat(monitor.admit(AdmissionMode.REGULAR)).isNotNull();
        assertCode(() -> monitor.admit(AdmissionMode.INTAKE), "RECOVERY_IN_PROGRESS");
    }

    @Test
    void withoutALeaseNothingIsAdmitted() {
        FenceMonitor monitor = monitor();
        for (AdmissionMode mode : AdmissionMode.values()) {
            assertCode(() -> monitor.admit(mode), "RECOVERY_FENCE_UNAVAILABLE");
        }
    }

    @Test
    void aServiceCannotBeBuiltWithoutRoots() {
        FenceProperties noRoots = new FenceProperties(
                "sandbox",
                "d",
                "wallet",
                URI.create("http://x.invalid"),
                "t",
                "k",
                0,
                Set.of(),
                Set.of(),
                1,
                false,
                null,
                null,
                null);
        assertThatThrownBy(() -> new FenceMonitor(noRoots, (c, g) -> null, () -> gate, clock::get, () -> "a"))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void theStateBeforeTheFirstEpochIsRefusedWhenTheEventTableShowsALaterEpoch() {
        answerWith(0, "LEGACY");
        // The row of the gate was set back to epoch 0 but its event table still records epoch 1.
        gate = new GateView.State(0, "FENCED", 0, 1);

        FenceMonitor monitor = monitor(0, true);

        assertThat(monitor.refresh()).isFalse();
        assertThat(monitor.lease()).isEmpty();
        // An event table with nothing beyond epoch 0 does not stop a configured legacy service.
        gate = new GateView.State(0, "FENCED", 0, 0);
        assertThat(monitor.refresh()).isTrue();
    }

    @Test
    void aStateThatCannotBeParsedRemovesTheLeaseAtOnce() {
        FenceMonitor monitor = monitor();
        answerWith(1, "FENCED");
        assertThat(monitor.refresh()).isTrue();

        // An answer without a statement, then a proof without keys: neither is a Problem of the
        // verifier but a runtime failure of reading it, which must not leave the old lease standing.
        answers = (challenge, reported) -> new LeaseSource.Answer(null, null, null);
        assertThat(monitor.refresh()).isFalse();
        assertThat(monitor.lease()).isEmpty();

        answerWith(1, "FENCED");
        assertThat(monitor.refresh()).isTrue();
        gate = new GateView.State(1, "OPEN", 0);
        answers = (challenge, reported) -> signed(
                fixture.openLease(challenge),
                new ReopeningVerifier.Proof(
                        null, null, null, null, null, List.of(new ReopeningVerifier.Approval(null, null))));
        assertThat(monitor.refresh()).isFalse();
        assertThat(monitor.lease()).isEmpty();
    }

    @Test
    void everyListenerIsToldOfARefusal() {
        FenceMonitor monitor = monitor();
        java.util.List<String> first = new java.util.ArrayList<>();
        java.util.List<String> second = new java.util.ArrayList<>();
        monitor.onRefusal(first::add);
        monitor.onRefusal(second::add);

        monitor.recordRefusal("RECOVERY_IN_PROGRESS");

        assertThat(first).containsExactly("RECOVERY_IN_PROGRESS");
        assertThat(second).containsExactly("RECOVERY_IN_PROGRESS");
    }

    @Test
    void aRefusalForAWatermarkRegressionFencesAndStaysFencedEvenIfTheNextAnswerIsOpen() {
        FenceMonitor monitor = monitor();
        gate = new GateView.State(1, "OPEN", 5);
        answerOpen();
        assertThat(monitor.refresh()).isTrue();
        assertThat(monitor.admit(AdmissionMode.REGULAR).epoch()).isEqualTo(1);

        regression = true;
        assertThat(monitor.refresh()).isFalse();

        assertThat(monitor.lease()).isEmpty();
        assertCode(() -> monitor.admit(AdmissionMode.REGULAR), "RECOVERY_FENCE_UNAVAILABLE");
        // Whatever answers next, a valid open lease of the same epoch is not accepted again.
        regression = false;
        assertThat(monitor.refresh()).isFalse();
        assertThat(monitor.refresh()).isFalse();
        assertThat(monitor.lease()).isEmpty();
        assertCode(() -> monitor.admit(AdmissionMode.REGULAR), "RECOVERY_FENCE_UNAVAILABLE");
    }

    @Test
    void onlyALeaseOfALaterEpochIsAcceptedAfterAWatermarkRegression() {
        FenceMonitor monitor = monitor();
        gate = new GateView.State(1, "OPEN", 5);
        regression = true;
        assertThat(monitor.refresh()).isFalse();
        regression = false;

        // A new incident: the control plane states a later epoch, in which this service has a floor of its own.
        answerWith(2, "FENCED");
        assertThat(monitor.refresh()).isTrue();

        assertThat(monitor.lease().orElseThrow().epoch()).isEqualTo(2);
        assertCode(() -> monitor.admit(AdmissionMode.REGULAR), "RECOVERY_IN_PROGRESS");
    }

    @Test
    void anAnswerThatIsNotARegressionRefusalNeverLatches() {
        FenceMonitor monitor = monitor();
        gate = new GateView.State(1, "OPEN", 5);
        answerOpen();
        unanswered = true;
        assertThat(monitor.refresh()).isFalse();
        unanswered = false;

        assertThat(monitor.refresh()).isTrue();
        assertThat(monitor.admit(AdmissionMode.REGULAR).epoch()).isEqualTo(1);
    }
}
