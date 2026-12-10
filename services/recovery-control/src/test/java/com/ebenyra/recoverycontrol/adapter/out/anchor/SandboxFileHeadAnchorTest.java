package com.ebenyra.recoverycontrol.adapter.out.anchor;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.ebenyra.recoverycontrol.domain.AnchorFailure;
import com.ebenyra.recoverycontrol.domain.AnchoredCommitment;
import com.ebenyra.recoverycontrol.domain.HeadCommitment;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.GeneralSecurityException;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.Signature;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * The contract of an anchor (ADR-023) against the sandbox file adapter: the next commitment only, a chain that verifies
 * on every read, and every way that a chain can be damaged. The adapter is a sandbox stand-in; what these tests prove is
 * the contract, not independence.
 */
class SandboxFileHeadAnchorTest {

    @TempDir
    Path directory;

    private KeyPair key;
    private Path file;
    private SandboxFileHeadAnchor anchor;

    @BeforeEach
    void open() throws GeneralSecurityException {
        key = KeyPairGenerator.getInstance("Ed25519").generateKeyPair();
        file = directory.resolve("anchor.log");
        anchor = new SandboxFileHeadAnchor(
                file, Base64.getEncoder().encodeToString(key.getPublic().getEncoded()));
    }

    private static String digest(long n) {
        return String.format("%064x", n);
    }

    private String sign(HeadCommitment commitment, KeyPair by) throws GeneralSecurityException {
        Signature signature = Signature.getInstance("Ed25519");
        signature.initSign(by.getPrivate());
        signature.update(commitment.bytes());
        return Base64.getEncoder().encodeToString(signature.sign());
    }

    private HeadCommitment next(Optional<AnchoredCommitment> before, long logSequence, long epoch) {
        return new HeadCommitment(
                "sandbox",
                "unit",
                before.map(c -> c.commitment().anchorSequence() + 1).orElse(1L),
                logSequence,
                digest(logSequence),
                epoch,
                "OPEN",
                1,
                before.map(AnchoredCommitment::digest).orElse(HeadCommitment.GENESIS),
                Instant.parse("2026-12-10T00:00:00Z"));
    }

    private void append(long logSequence, long epoch) throws GeneralSecurityException {
        HeadCommitment commitment = next(anchor.latest(), logSequence, epoch);
        anchor.append(commitment, sign(commitment, key));
    }

    private void expect(AnchorFailure.Kind kind, Runnable action) {
        assertThatThrownBy(action::run)
                .isInstanceOfSatisfying(
                        AnchorFailure.class,
                        failure -> assertThat(failure.kind()).isEqualTo(kind));
    }

    @Test
    void anEmptyAnchorHoldsNothingAndACommitmentIsReadBackExactly() throws Exception {
        assertThat(anchor.latest()).isEmpty();

        append(5, 1);
        append(9, 1);

        AnchoredCommitment newest = anchor.latest().orElseThrow();
        assertThat(newest.commitment().anchorSequence()).isEqualTo(2);
        assertThat(newest.commitment().logSequence()).isEqualTo(9);
        assertThat(newest.commitment().logDigest()).isEqualTo(digest(9));
        assertThat(newest.commitment().previous()).isNotEqualTo(HeadCommitment.GENESIS);
        assertThat(Files.readAllLines(file)).hasSize(2);
    }

    @Test
    void aCommitmentIsOnlyEverTheNextOfTheChain() throws Exception {
        append(5, 1);
        HeadCommitment oldPosition = next(anchor.latest(), 5, 1);

        // The same sequence twice, a gap, a wrong predecessor, and going back are all refused and leave the file alone.
        HeadCommitment repeated = new HeadCommitment(
                "sandbox", "unit", 1, 6, digest(6), 1, "OPEN", 1, HeadCommitment.GENESIS, Instant.now());
        expect(AnchorFailure.Kind.CONFLICT, () -> appendRaw(repeated));
        HeadCommitment gap = new HeadCommitment(
                "sandbox",
                "unit",
                3,
                6,
                digest(6),
                1,
                "OPEN",
                1,
                anchor.latest().orElseThrow().digest(),
                Instant.now());
        expect(AnchorFailure.Kind.CONFLICT, () -> appendRaw(gap));
        HeadCommitment wrongPrevious =
                new HeadCommitment("sandbox", "unit", 2, 6, digest(6), 1, "OPEN", 1, digest(99), Instant.now());
        expect(AnchorFailure.Kind.CONFLICT, () -> appendRaw(wrongPrevious));
        HeadCommitment backwards = new HeadCommitment(
                "sandbox",
                "unit",
                2,
                4,
                digest(4),
                1,
                "OPEN",
                1,
                anchor.latest().orElseThrow().digest(),
                Instant.now());
        expect(AnchorFailure.Kind.CONFLICT, () -> appendRaw(backwards));
        assertThat(oldPosition.anchorSequence()).isEqualTo(2);
        assertThat(Files.readAllLines(file)).hasSize(1);
    }

    private void appendRaw(HeadCommitment commitment) {
        try {
            anchor.append(commitment, sign(commitment, key));
        } catch (GeneralSecurityException failure) {
            throw new IllegalStateException(failure);
        }
    }

    @Test
    void aCommitmentThatTheAnchorKeyDidNotSignIsRefused() throws Exception {
        KeyPair stranger = KeyPairGenerator.getInstance("Ed25519").generateKeyPair();
        HeadCommitment commitment = next(Optional.empty(), 5, 1);

        expect(AnchorFailure.Kind.CORRUPT, () -> {
            try {
                anchor.append(commitment, sign(commitment, stranger));
            } catch (GeneralSecurityException failure) {
                throw new IllegalStateException(failure);
            }
        });

        assertThat(anchor.latest()).isEmpty();
    }

    @Test
    void twoWritersThatAppendTheSameNumberAtOnceCannotBothSucceed() throws Exception {
        append(5, 1);
        HeadCommitment competing = next(anchor.latest(), 8, 1);
        String signature = sign(competing, key);
        List<CompletableFuture<Boolean>> writers = new ArrayList<>();
        for (int i = 0; i < 6; i++) {
            writers.add(CompletableFuture.supplyAsync(() -> {
                try {
                    anchor.append(competing, signature);
                    return true;
                } catch (AnchorFailure conflict) {
                    return false;
                }
            }));
        }

        long winners =
                writers.stream().map(CompletableFuture::join).filter(won -> won).count();

        assertThat(winners).isEqualTo(1);
        assertThat(Files.readAllLines(file)).hasSize(2);
    }

    @Test
    void aTruncatedFileIsCorruptAndSoIsALineThatWasCutInTheMiddle() throws Exception {
        append(5, 1);
        append(9, 1);
        String content = Files.readString(file);

        Files.writeString(file, content.substring(0, content.length() - 20));
        expect(AnchorFailure.Kind.CORRUPT, anchor::latest);
        expect(AnchorFailure.Kind.CORRUPT, () -> appendAfterDamage());
    }

    private void appendAfterDamage() {
        HeadCommitment commitment =
                new HeadCommitment("sandbox", "unit", 3, 12, digest(12), 1, "OPEN", 1, digest(1), Instant.now());
        appendRaw(commitment);
    }

    @Test
    void aLineThatWasAlteredOrRemovedFromTheMiddleOrReorderedBreaksTheChain() throws Exception {
        append(5, 1);
        append(9, 1);
        append(12, 1);
        List<String> lines = new ArrayList<>(Files.readAllLines(file));

        // A line removed from the middle: the third names the digest of a line that is no longer before it.
        Files.write(file, List.of(lines.get(0), lines.get(2)), StandardCharsets.US_ASCII);
        expect(AnchorFailure.Kind.CORRUPT, anchor::latest);

        // Two lines swapped.
        Files.write(file, List.of(lines.get(1), lines.get(0), lines.get(2)), StandardCharsets.US_ASCII);
        expect(AnchorFailure.Kind.CORRUPT, anchor::latest);

        // A character of a statement changed: its signature no longer verifies.
        String altered =
                lines.get(1).replace(lines.get(1).charAt(40), lines.get(1).charAt(40) == 'A' ? 'B' : 'A');
        Files.write(file, List.of(lines.get(0), altered, lines.get(2)), StandardCharsets.US_ASCII);
        expect(AnchorFailure.Kind.CORRUPT, anchor::latest);

        // The chain written again whole is accepted.
        Files.write(file, lines, StandardCharsets.US_ASCII);
        assertThat(anchor.latest().orElseThrow().commitment().logSequence()).isEqualTo(12);
    }

    @Test
    void aChainSignedByAnotherKeyIsNotTheChainOfThisAnchor() throws Exception {
        append(5, 1);
        KeyPair other = KeyPairGenerator.getInstance("Ed25519").generateKeyPair();
        SandboxFileHeadAnchor foreign = new SandboxFileHeadAnchor(
                file, Base64.getEncoder().encodeToString(other.getPublic().getEncoded()));

        expect(AnchorFailure.Kind.CORRUPT, foreign::latest);
    }

    @Test
    void aPathThatCannotBeReadIsUnavailableAndNotAnEmptyAnchor() throws IOException {
        Path folder = Files.createDirectory(directory.resolve("folder"));
        SandboxFileHeadAnchor unreadable = new SandboxFileHeadAnchor(
                folder, Base64.getEncoder().encodeToString(key.getPublic().getEncoded()));

        expect(AnchorFailure.Kind.UNAVAILABLE, unreadable::latest);
    }

    @Test
    void aCommitmentHasOneCanonicalFormAndNothingElseParses() throws Exception {
        HeadCommitment commitment = next(Optional.empty(), 5, 2);

        assertThat(HeadCommitment.parse(commitment.bytes())).isEqualTo(commitment);
        assertThat(commitment.digest()).hasSize(64);
        byte[] extra =
                (new String(commitment.bytes(), StandardCharsets.UTF_8) + "x=1\n").getBytes(StandardCharsets.UTF_8);
        assertThatThrownBy(() -> HeadCommitment.parse(extra)).isInstanceOf(RuntimeException.class);
        assertThatThrownBy(() -> new HeadCommitment(
                        "sandbox", "unit", 0, 5, digest(5), 1, "OPEN", 1, HeadCommitment.GENESIS, Instant.now()))
                .isInstanceOf(RuntimeException.class);
    }
}
