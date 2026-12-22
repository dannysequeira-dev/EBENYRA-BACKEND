package com.ebenyra.recoverycontrol.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.ebenyra.common.domain.exceptions.Problem;
import com.ebenyra.common.recoverytrust.LeaseStatement;
import com.ebenyra.recoverycontrol.application.port.AnchorMetrics;
import com.ebenyra.recoverycontrol.application.port.AnchorSigner;
import com.ebenyra.recoverycontrol.application.port.ControlClock;
import com.ebenyra.recoverycontrol.application.port.ControlLog;
import com.ebenyra.recoverycontrol.application.port.HeadAnchor;
import com.ebenyra.recoverycontrol.domain.AnchorFailure;
import com.ebenyra.recoverycontrol.domain.AnchoredCommitment;
import com.ebenyra.recoverycontrol.domain.ControlIdentity;
import com.ebenyra.recoverycontrol.domain.HeadCommitment;
import com.ebenyra.recoverycontrol.domain.LogPosition;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;

/**
 * The use of the anchor, with a memory anchor that keeps the contract of {@link HeadAnchor}: the next commitment only,
 * nothing deleted. The sandbox file adapter is tested on its own; the real control plane against a restored database is
 * {@code ControlPlaneRollbackIT}.
 */
class AnchorServiceTest {

    private static final ControlIdentity IDENTITY = new ControlIdentity("sandbox", "unit");
    private static final Duration VERIFY_EVERY = Duration.ofSeconds(5);
    private static final Duration GRACE = Duration.ofSeconds(60);

    private static String digest(long sequence) {
        return String.format("%064x", sequence);
    }

    /** The local control log: entry n has digest n, so that a fork is an entry with another digest. */
    private static final class Log implements ControlLog {
        long latest;
        final List<Long> forked = new ArrayList<>();

        @Override
        public long enter(String kind, byte[] body, String actor) {
            return ++latest;
        }

        @Override
        public LogPosition latest() {
            return new LogPosition(latest, digest(latest));
        }

        @Override
        public Optional<String> digestAt(long sequence) {
            if (sequence < 1 || sequence > latest) {
                return Optional.empty();
            }
            return Optional.of(forked.contains(sequence) ? digest(sequence + 1_000_000) : digest(sequence));
        }
    }

    private static final class Memory implements HeadAnchor {
        final List<AnchoredCommitment> chain = new ArrayList<>();
        boolean unreadable;
        boolean unwritable;
        boolean corrupt;
        int appends;

        @Override
        public Optional<AnchoredCommitment> latest() {
            if (unreadable) {
                throw new AnchorFailure(AnchorFailure.Kind.UNAVAILABLE, "down");
            }
            if (corrupt) {
                throw new AnchorFailure(AnchorFailure.Kind.CORRUPT, "tampered");
            }
            return chain.isEmpty() ? Optional.empty() : Optional.of(chain.getLast());
        }

        @Override
        public void append(HeadCommitment commitment, String signature) {
            if (unwritable) {
                throw new AnchorFailure(AnchorFailure.Kind.UNAVAILABLE, "down");
            }
            long next = chain.isEmpty() ? 1 : chain.getLast().commitment().anchorSequence() + 1;
            String previous =
                    chain.isEmpty() ? HeadCommitment.GENESIS : chain.getLast().digest();
            if (commitment.anchorSequence() != next || !commitment.previous().equals(previous)) {
                throw new AnchorFailure(AnchorFailure.Kind.CONFLICT, "not the next");
            }
            chain.add(new AnchoredCommitment(commitment, signature));
            appends++;
        }
    }

    private static final class Clock implements ControlClock {
        Instant now = Instant.parse("2026-12-10T00:00:00Z");

        @Override
        public Instant now() {
            return now;
        }

        void pass(Duration time) {
            now = now.plus(time);
        }
    }

    private static final class Recorded implements AnchorMetrics {
        final List<String> events = new ArrayList<>();

        @Override
        public void verified(String state) {
            events.add("verified:" + state);
        }

        @Override
        public void appended(long anchorSequence) {
            events.add("appended:" + anchorSequence);
        }

        @Override
        public void failed(String kind) {
            events.add("failed:" + kind);
        }
    }

    private final Log log = new Log();
    private final Memory anchor = new Memory();
    private final Clock clock = new Clock();
    private final Recorded metrics = new Recorded();
    private final AnchorSigner signer = new AnchorSigner() {
        @Override
        public boolean available() {
            return true;
        }

        @Override
        public String sign(byte[] commitment) {
            return "signed";
        }
    };

    private AnchorService service() {
        return new AnchorService(anchor, signer, log, clock, IDENTITY, metrics, VERIFY_EVERY, GRACE);
    }

    private static LeaseStatement lease(String phase, long position, long epoch) {
        return new LeaseStatement(
                "sandbox",
                "unit",
                "wallet",
                "challenge",
                "2026-12-10T00:00:00Z",
                10_000,
                epoch,
                phase,
                false,
                "-",
                0,
                position + ":" + digest(position),
                1,
                "-",
                "-",
                0,
                epoch,
                0);
    }

    private void committed(long anchorSequence, long position) {
        String previous = anchor.chain.isEmpty()
                ? HeadCommitment.GENESIS
                : anchor.chain.getLast().digest();
        anchor.chain.add(new AnchoredCommitment(
                new HeadCommitment(
                        "sandbox",
                        "unit",
                        anchorSequence,
                        position,
                        digest(position),
                        1,
                        "OPEN",
                        1,
                        previous,
                        clock.now),
                "signed"));
    }

    @Test
    void withNoAnchorTheServiceSaysSoAndChangesNothing() {
        AnchorService none = new AnchorService(null, null, log, clock, IDENTITY, metrics, VERIFY_EVERY, GRACE);

        assertThat(none.state()).isEqualTo(AnchorService.State.DISABLED);
        assertThat(none.verify()).isEqualTo(AnchorService.State.DISABLED);
        none.beforeSigning(lease("OPEN", 5, 1));
        assertThat(anchor.chain).isEmpty();
    }

    @Test
    void anAnchorWithoutAKeyToSignDoesNotStart() {
        AnchorSigner none = new AnchorSigner() {
            @Override
            public boolean available() {
                return false;
            }

            @Override
            public String sign(byte[] commitment) {
                throw new IllegalStateException();
            }
        };

        assertThatThrownBy(() -> new AnchorService(anchor, none, log, clock, IDENTITY, metrics, VERIFY_EVERY, GRACE))
                .isInstanceOf(IllegalStateException.class);
    }

    @Test
    void anOpeningLeaseIsNotSignedUntilItsLogPositionIsAnchored() {
        log.latest = 5;
        AnchorService service = service();

        service.beforeSigning(lease("OPEN", 5, 1));

        assertThat(anchor.chain).hasSize(1);
        HeadCommitment first = anchor.chain.getFirst().commitment();
        assertThat(first.logSequence()).isEqualTo(5);
        assertThat(first.logDigest()).isEqualTo(digest(5));
        assertThat(first.previous()).isEqualTo(HeadCommitment.GENESIS);
        assertThat(first.phase()).isEqualTo("OPEN");
        assertThat(anchor.chain.getFirst().signature()).isEqualTo("signed");
    }

    @Test
    void aPositionThatIsAlreadyAnchoredIsNotAnchoredAgainAndALaterOneChainsOnTheEarlier() {
        log.latest = 7;
        AnchorService service = service();
        service.beforeSigning(lease("OPEN", 5, 1));
        service.beforeSigning(lease("OPEN", 5, 1));
        assertThat(anchor.appends).isEqualTo(1);

        service.beforeSigning(lease("OPEN", 7, 1));

        assertThat(anchor.chain).hasSize(2);
        assertThat(anchor.chain.get(1).commitment().previous())
                .isEqualTo(anchor.chain.get(0).digest());
        assertThat(anchor.chain.get(1).commitment().anchorSequence()).isEqualTo(2);
    }

    @Test
    void anOpeningThatCannotBeAnchoredIsRefusedButFencingIsStillGiven() {
        log.latest = 5;
        anchor.unwritable = true;
        AnchorService service = service();

        assertThatThrownBy(() -> service.beforeSigning(lease("OPEN", 5, 1)))
                .isInstanceOfSatisfying(
                        Problem.class, problem -> assertThat(problem.code()).isEqualTo(AnchorService.UNAVAILABLE));
        // The safe direction does not wait for the anchor.
        service.beforeSigning(lease("FENCED", 5, 1));
        service.beforeSigning(lease("FENCING", 5, 1));
        assertThat(anchor.chain).isEmpty();
    }

    @Test
    void aRestoredControlPlaneIsDetectedWhenTheAnchorIsAheadOfItsLogAndEveryLeaseIsRefused() {
        committed(1, 50);
        log.latest = 30;
        AnchorService service = service();

        assertThat(service.verify()).isEqualTo(AnchorService.State.ROLLBACK_DETECTED);

        for (String phase : List.of("OPEN", "FENCING", "FENCED", "RESTORING", "REASSERTING", "RECONCILING")) {
            assertThatThrownBy(() -> service.beforeSigning(lease(phase, 30, 1)))
                    .isInstanceOfSatisfying(Problem.class, problem -> {
                        assertThat(problem.code()).isEqualTo(AnchorService.ROLLBACK);
                        assertThat(problem.retryable()).isFalse();
                    });
        }
        assertThat(metrics.events).contains("verified:ROLLBACK_DETECTED");
    }

    @Test
    void aDetectionIsStickyEvenWhenTheRestoredLogGrowsPastTheCommittedPosition() {
        committed(1, 50);
        log.latest = 30;
        AnchorService service = service();
        service.verify();

        log.latest = 80;
        clock.pass(Duration.ofMinutes(5));

        assertThat(service.verify()).isEqualTo(AnchorService.State.ROLLBACK_DETECTED);
        assertThatThrownBy(() -> service.beforeSigning(lease("OPEN", 80, 1))).isInstanceOf(Problem.class);
        assertThat(anchor.chain).hasSize(1);
    }

    @Test
    void aControlPlaneWhoseLogDiffersAtTheCommittedPositionIsAForkAndIsRefused() {
        committed(1, 50);
        log.latest = 90;
        log.forked.add(50L);
        AnchorService service = service();

        assertThat(service.verify()).isEqualTo(AnchorService.State.FORK_DETECTED);
        assertThatThrownBy(() -> service.beforeSigning(lease("OPEN", 90, 1))).isInstanceOf(Problem.class);
    }

    @Test
    void aLogThatIsAheadOfTheAnchorIsNotARollbackAndIsAnchoredAtTheNextOpening() {
        // The control plane committed locally and stopped before it could append: the anchor is behind, not ahead.
        committed(1, 5);
        log.latest = 9;
        AnchorService service = service();

        assertThat(service.verify()).isEqualTo(AnchorService.State.VERIFIED);
        service.beforeSigning(lease("OPEN", 9, 1));

        assertThat(anchor.chain).hasSize(2);
        assertThat(anchor.chain.getLast().commitment().logSequence()).isEqualTo(9);
    }

    @Test
    void anAnchorThatShrinksIsDetectedAndSoIsOneThatNoLongerVerifies() {
        log.latest = 10;
        committed(1, 5);
        committed(2, 8);
        AnchorService service = service();
        assertThat(service.verify()).isEqualTo(AnchorService.State.VERIFIED);

        anchor.chain.removeLast();
        clock.pass(Duration.ofMinutes(1));
        assertThat(service.verify()).isEqualTo(AnchorService.State.ANCHOR_REGRESSION);
        assertThatThrownBy(() -> service.beforeSigning(lease("OPEN", 10, 1))).isInstanceOf(Problem.class);

        Memory tampered = new Memory();
        tampered.corrupt = true;
        AnchorService other = new AnchorService(tampered, signer, log, clock, IDENTITY, metrics, VERIFY_EVERY, GRACE);
        assertThat(other.verify()).isEqualTo(AnchorService.State.ANCHOR_REGRESSION);
    }

    @Test
    void anOutageIsNeitherAPassNorARollbackAndOpeningLeasesStopOnceTheGraceIsOver() {
        log.latest = 5;
        AnchorService service = service();
        service.beforeSigning(lease("OPEN", 5, 1));

        anchor.unreadable = true;
        clock.pass(Duration.ofSeconds(10));
        // Within the grace the opening that is already anchored is still given.
        service.beforeSigning(lease("OPEN", 5, 1));
        assertThat(service.state()).isEqualTo(AnchorService.State.UNVERIFIED);

        clock.pass(Duration.ofSeconds(120));
        assertThatThrownBy(() -> service.beforeSigning(lease("OPEN", 5, 1)))
                .isInstanceOfSatisfying(
                        Problem.class, problem -> assertThat(problem.code()).isEqualTo(AnchorService.UNAVAILABLE));
        service.beforeSigning(lease("FENCED", 5, 1));
        assertThat(metrics.events).contains("failed:UNAVAILABLE");

        anchor.unreadable = false;
        service.beforeSigning(lease("OPEN", 5, 1));
        assertThat(service.state()).isEqualTo(AnchorService.State.VERIFIED);
    }

    @Test
    void aConflictFromAnotherWriterRefusesTheOpeningAndForcesAnotherVerification() {
        log.latest = 6;
        AnchorService service = service();
        service.verify();
        // Another writer appended number one after this service looked.
        committed(1, 3);

        assertThatThrownBy(() -> service.beforeSigning(lease("OPEN", 6, 1))).isInstanceOf(Problem.class);

        // The next attempt reads the chain again and chains onto what the other writer appended.
        service.beforeSigning(lease("OPEN", 6, 1));
        assertThat(anchor.chain).hasSize(2);
        assertThat(anchor.chain.getLast().commitment().anchorSequence()).isEqualTo(2);
    }

    @Test
    void anAnchorOfAnotherDeploymentIsNotTheAnchorOfThisOne() {
        log.latest = 10;
        anchor.chain.add(new AnchoredCommitment(
                new HeadCommitment(
                        "sandbox", "elsewhere", 1, 5, digest(5), 1, "OPEN", 1, HeadCommitment.GENESIS, clock.now),
                "signed"));
        AnchorService service = service();

        assertThat(service.verify()).isEqualTo(AnchorService.State.FORK_DETECTED);
        assertThatThrownBy(() -> service.beforeSigning(lease("OPEN", 10, 1))).isInstanceOf(Problem.class);
    }
}
