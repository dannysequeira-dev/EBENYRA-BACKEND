package com.ebenyra.recoverycontrol.adapter.out.anchor;

import com.ebenyra.common.recoverytrust.SignedStatements;
import com.ebenyra.recoverycontrol.application.port.HeadAnchor;
import com.ebenyra.recoverycontrol.domain.AnchorFailure;
import com.ebenyra.recoverycontrol.domain.AnchoredCommitment;
import com.ebenyra.recoverycontrol.domain.HeadCommitment;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Optional;

/**
 * <strong>SANDBOX AND TESTS ONLY: not an independent failure domain and not a write-once store.</strong> A hash-chained
 * file of commitments, one line each: the Base64 of the commitment, a tab and the Base64 of the signature. It exists so
 * that the contract of {@link HeadAnchor} can run and be tested. Whoever can write this file can rewrite it, and a file on
 * a volume that a restore touches proves nothing against that restore. A real anchor lives outside the hosts that a restore
 * reaches, takes a credential of its own and cannot be rewritten; none is selected, and this class must never be
 * described as one.
 *
 * <p>Every read and every append verifies the whole chain: each line parses canonically, its signature verifies with the
 * configured anchor key, its sequence is one more than the line before, it names the digest of that line, and its log
 * position and epoch never go back. An append is the next line only, under an exclusive file lock (and, inside one JVM,
 * a monitor, because a file lock does not exclude another channel of the same JVM), and is forced to disk.
 */
public final class SandboxFileHeadAnchor implements HeadAnchor {

    private static final int MAX_LINES = 100_000;
    private static final int MAX_LINE_BYTES = 4096;

    private final Path file;
    private final String publicKey;

    /** @param publicKey Base64 of the public anchor key, the one that the anchor verifies every commitment with */
    public SandboxFileHeadAnchor(Path file, String publicKey) {
        this.file = file;
        this.publicKey = publicKey;
    }

    @Override
    public synchronized Optional<AnchoredCommitment> latest() {
        try (FileChannel channel =
                FileChannel.open(file, StandardOpenOption.CREATE, StandardOpenOption.READ, StandardOpenOption.WRITE)) {
            // A shared lock would do for a reader, but an exclusive one keeps a reader from seeing half a line.
            FileLock lock = channel.lock();
            try {
                List<AnchoredCommitment> chain = read(channel);
                return chain.isEmpty() ? Optional.empty() : Optional.of(chain.getLast());
            } finally {
                lock.release();
            }
        } catch (IOException failure) {
            throw new AnchorFailure(AnchorFailure.Kind.UNAVAILABLE, "The anchor file cannot be read: " + failure);
        }
    }

    @Override
    public synchronized void append(HeadCommitment commitment, String signature) {
        if (!SignedStatements.verifies(commitment.bytes(), signature, publicKey)) {
            throw new AnchorFailure(AnchorFailure.Kind.CORRUPT, "The signature of the commitment does not verify");
        }
        try (FileChannel channel =
                FileChannel.open(file, StandardOpenOption.CREATE, StandardOpenOption.READ, StandardOpenOption.WRITE)) {
            FileLock lock = channel.lock();
            try {
                List<AnchoredCommitment> chain = read(channel);
                long next = chain.isEmpty() ? 1 : chain.getLast().commitment().anchorSequence() + 1;
                String previous = chain.isEmpty()
                        ? HeadCommitment.GENESIS
                        : chain.getLast().digest();
                if (commitment.anchorSequence() != next
                        || !commitment.previous().equals(previous)) {
                    throw new AnchorFailure(
                            AnchorFailure.Kind.CONFLICT,
                            "The commitment is not the next of the chain: it expects " + next);
                }
                if (!chain.isEmpty()) {
                    HeadCommitment before = chain.getLast().commitment();
                    if (commitment.logSequence() < before.logSequence() || commitment.epoch() < before.epoch()) {
                        throw new AnchorFailure(AnchorFailure.Kind.CONFLICT, "A commitment never goes back");
                    }
                }
                String line = Base64.getEncoder().encodeToString(commitment.bytes()) + "\t" + signature + "\n";
                channel.position(channel.size());
                ByteBuffer bytes = ByteBuffer.wrap(line.getBytes(StandardCharsets.US_ASCII));
                while (bytes.hasRemaining()) {
                    channel.write(bytes);
                }
                channel.force(true);
            } finally {
                lock.release();
            }
        } catch (IOException failure) {
            throw new AnchorFailure(AnchorFailure.Kind.UNAVAILABLE, "The anchor file cannot be written: " + failure);
        }
    }

    private List<AnchoredCommitment> read(FileChannel channel) throws IOException {
        long size = channel.size();
        if (size > (long) MAX_LINES * MAX_LINE_BYTES) {
            throw new AnchorFailure(AnchorFailure.Kind.CORRUPT, "The anchor file is larger than any chain it may hold");
        }
        ByteBuffer all = ByteBuffer.allocate((int) size);
        channel.position(0);
        int read = 0;
        while (all.hasRemaining() && read >= 0) {
            read = channel.read(all);
        }
        String text = new String(all.array(), StandardCharsets.US_ASCII);
        if (!text.isEmpty() && !text.endsWith("\n")) {
            throw new AnchorFailure(AnchorFailure.Kind.CORRUPT, "The anchor file ends in the middle of a line");
        }
        List<AnchoredCommitment> chain = new ArrayList<>();
        HeadCommitment before = null;
        for (String line : text.split("\n", -1)) {
            if (line.isEmpty()) {
                continue;
            }
            if (line.length() > MAX_LINE_BYTES) {
                throw new AnchorFailure(AnchorFailure.Kind.CORRUPT, "A line of the anchor file is too long");
            }
            AnchoredCommitment entry = verified(line, before);
            chain.add(entry);
            before = entry.commitment();
        }
        return chain;
    }

    private AnchoredCommitment verified(String line, HeadCommitment before) {
        String[] parts = line.split("\t", -1);
        if (parts.length != 2) {
            throw new AnchorFailure(AnchorFailure.Kind.CORRUPT, "A line of the anchor file is not a commitment");
        }
        HeadCommitment commitment;
        try {
            commitment = HeadCommitment.parse(Base64.getDecoder().decode(parts[0]));
        } catch (RuntimeException unreadable) {
            throw new AnchorFailure(AnchorFailure.Kind.CORRUPT, "A commitment of the anchor file does not parse");
        }
        if (!SignedStatements.verifies(commitment.bytes(), parts[1], publicKey)) {
            throw new AnchorFailure(AnchorFailure.Kind.CORRUPT, "A signature of the anchor file does not verify");
        }
        long expected = before == null ? 1 : before.anchorSequence() + 1;
        String previous = before == null ? HeadCommitment.GENESIS : before.digest();
        if (commitment.anchorSequence() != expected || !commitment.previous().equals(previous)) {
            throw new AnchorFailure(
                    AnchorFailure.Kind.CORRUPT, "The chain of the anchor file is broken at " + expected);
        }
        if (before != null
                && (commitment.logSequence() < before.logSequence()
                        || commitment.epoch() < before.epoch()
                        || !commitment.environment().equals(before.environment())
                        || !commitment.deployment().equals(before.deployment()))) {
            throw new AnchorFailure(
                    AnchorFailure.Kind.CORRUPT, "The chain of the anchor file goes back at " + expected);
        }
        return new AnchoredCommitment(commitment, parts[1]);
    }
}
