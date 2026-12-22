package com.ebenyra.reconciliation.domain;

import java.util.UUID;
import java.util.regex.Pattern;

/**
 * What Reconciliation derives, for one finding, as the only quarantine that may stand for it: which
 * operation or reservation is under recovery, which operation alone may complete it, and the fingerprint of the
 * one intent that may do so. The recovery control plane accepts a quarantine for a finding only when it equals the
 * proposal that the run stated for that finding, so a quarantine states nothing that Reconciliation did not
 * derive from the owners and from Transactions.
 *
 * <p>A finding with no proposal cannot be resolved by quarantine at all. {@link #NONE} says so in a statement,
 * which carries the digest of the proposal and not its text.
 *
 * @param category {@code OPERATION}, {@code RESERVATION} or {@code LEGACY}
 */
public record QuarantineProposal(String category, UUID subject, UUID expectedOperation, String intentHash) {

    /** The text of a finding that no quarantine can resolve. */
    public static final String NONE = "-";

    private static final Pattern HASH = Pattern.compile("[0-9a-f]{64}");

    public QuarantineProposal {
        if (!category.equals("OPERATION") && !category.equals("RESERVATION") && !category.equals("LEGACY")) {
            throw new IllegalArgumentException("No such category of quarantine");
        }
        if (!HASH.matcher(intentHash).matches()) {
            throw new IllegalArgumentException("An intent fingerprint is 64 lowercase hexadecimal characters");
        }
    }

    /** The proposal, or null when the fingerprint is absent or malformed: nothing is proposed for it. */
    public static QuarantineProposal ofOrNull(String category, UUID subject, UUID expectedOperation, String intent) {
        if (intent == null || !HASH.matcher(intent).matches() || subject == null || expectedOperation == null) {
            return null;
        }
        return new QuarantineProposal(category, subject, expectedOperation, intent);
    }

    /** {@code category:subject:expected-operation:intent-hash}, the form of the statement and of the database. */
    public String text() {
        return String.join(":", category, subject.toString(), expectedOperation.toString(), intentHash);
    }

    /** The text that the operator is shown, or {@link #NONE}. */
    public static String textOf(QuarantineProposal proposal) {
        return proposal == null ? NONE : proposal.text();
    }

    /** SHA-256 of {@link #text()}: what a statement carries, because a statement value is at most 128 characters. */
    public String digest() {
        return com.ebenyra.common.domain.identity.Digests.sha256Hex(text());
    }

    /** What a run states for a finding: the digest of its proposal, or {@link #NONE}. */
    public static String digestOf(QuarantineProposal proposal) {
        return proposal == null ? NONE : proposal.digest();
    }
}
