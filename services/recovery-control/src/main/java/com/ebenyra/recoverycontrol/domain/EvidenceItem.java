package com.ebenyra.recoverycontrol.domain;

import com.ebenyra.platform.core.Problem;
import java.util.List;
import java.util.Set;

/**
 * One piece of evidence about an incident. It is stated once, under a key that its content fixes, and
 * never changed.
 */
public sealed interface EvidenceItem {

    /** Which service, or the operator, may state a piece of evidence. */
    enum Submitter {
        RECONCILIATION,
        TRANSACTIONS,
        OPERATOR
    }

    EvidenceKind kind();

    String key();

    Submitter submitter();

    boolean acceptedIn(RecoveryPhase phase);

    static Problem invalid(String why) {
        return Problem.invalid("INVALID_EVIDENCE", why);
    }

    private static boolean reconciling(RecoveryPhase phase) {
        return phase == RecoveryPhase.RECONCILING || phase == RecoveryPhase.AWAITING_AUTHORIZATION;
    }

    /**
     * One reconciliation run of one scope.
     *
     * @param checkpoint the declared checkpoint that the run checked
     * @param findings what it found, each with the one quarantine that may stand for it
     */
    record Run(
            String scope,
            String runId,
            CheckpointSequence checkpoint,
            RunStatus status,
            String runDigest,
            List<Finding> findings)
            implements EvidenceItem {

        /**
         * One finding of a run.
         *
         * @param kind what kind of disagreement it is
         * @param proposal the SHA-256 of {@code category:subject:expected-operation:intent-hash}, the only
         *     quarantine that may stand for the finding as Reconciliation derived it from the owners and from
         *     Transactions; or {@link #NO_PROPOSAL}, when no quarantine can resolve it
         */
        public record Finding(String id, String kind, String proposal) {}

        /** A finding that quarantine cannot resolve: it needs a later run that no longer finds it. */
        public static final String NO_PROPOSAL = "-";

        public Run {
            findings = List.copyOf(findings);
            Set<String> identifiers = findings.stream().map(Finding::id).collect(java.util.stream.Collectors.toSet());
            if ((status == RunStatus.PASSED && !findings.isEmpty())
                    || (status == RunStatus.DISCREPANCIES && findings.isEmpty())
                    || identifiers.size() != findings.size()) {
                throw invalid("A passed run has no finding, and a run with discrepancies names each once");
            }
        }

        @Override
        public EvidenceKind kind() {
            return EvidenceKind.RUN;
        }

        @Override
        public String key() {
            return scope + "/" + runId;
        }

        @Override
        public Submitter submitter() {
            return Submitter.RECONCILIATION;
        }

        @Override
        public boolean acceptedIn(RecoveryPhase phase) {
            return reconciling(phase);
        }
    }

    enum RunStatus {
        PASSED,
        DISCREPANCIES,
        INCONCLUSIVE,
        FAILED
    }

    /**
     * A lost or ambiguous operation that only its original intent may complete.
     *
     * @param scope {@code tenant.book}, which must be the scope of the run that named the finding: a statement of
     *     one scope can never resolve a finding of another
     */
    record Quarantine(
            String category,
            String subject,
            String expectedOperation,
            String intentHash,
            String findingId,
            String scope)
            implements EvidenceItem {

        /** In the form of the proposal of a finding, which it must equal: the digest of its four values. */
        public String proposal() {
            return com.ebenyra.platform.core.Digests.sha256Hex(
                    String.join(":", category, subject, expectedOperation, intentHash));
        }

        @Override
        public EvidenceKind kind() {
            return EvidenceKind.QUARANTINE;
        }

        @Override
        public String key() {
            return findingId;
        }

        @Override
        public Submitter submitter() {
            return Submitter.TRANSACTIONS;
        }

        /**
         * Only while the incident reconciles: Transactions applies a quarantine only in that phase, so a quarantine
         * kept in any other phase could never have been applied.
         */
        @Override
        public boolean acceptedIn(RecoveryPhase phase) {
            return phase == RecoveryPhase.RECONCILING;
        }
    }

    /**
     * That Transactions applied a quarantine that the control plane kept, in its own database. An incident is not
     * eligible while a kept quarantine has no such statement, because a quarantine that was never applied isolates
     * nothing.
     *
     * @param proposal the proposal of the applied quarantine, which must equal that of the one that was kept
     */
    record QuarantineApplied(String findingId, String proposal) implements EvidenceItem {

        @Override
        public EvidenceKind kind() {
            return EvidenceKind.QUARANTINE;
        }

        @Override
        public String key() {
            return findingId + "/applied";
        }

        @Override
        public Submitter submitter() {
            return Submitter.TRANSACTIONS;
        }

        /** A fact that already happened, so it is also stated while the incident awaits and then unfreezes it. */
        @Override
        public boolean acceptedIn(RecoveryPhase phase) {
            return reconciling(phase);
        }
    }

    /** What sending one recorded step again led to. */
    record ReassertionStep(String owner, String operation, String step, Outcome outcome) implements EvidenceItem {

        public enum Outcome {
            APPLIED,
            ALREADY_APPLIED,
            /** Not answered, or refused while the pass still progressed: to be sent again, not an escalation. */
            RETRY,
            ESCALATED
        }

        public String command() {
            return owner + ":" + operation + ":" + step;
        }

        @Override
        public EvidenceKind kind() {
            return EvidenceKind.REASSERTION;
        }

        @Override
        public String key() {
            return owner + "/" + operation + "/" + step + "/" + outcome;
        }

        @Override
        public Submitter submitter() {
            return Submitter.TRANSACTIONS;
        }

        @Override
        public boolean acceptedIn(RecoveryPhase phase) {
            return phase == RecoveryPhase.REASSERTING;
        }
    }

    /**
     * The end of one pass over the recorded steps. A pass without progress ends reassertion.
     *
     * @param scope {@code ALL} or {@code tenant.book}: what the pass covered
     * @param progressed how many steps the pass applied
     * @param retrying how many steps are still to be sent again
     * @param escalations how many escalations stood when the pass ended
     * @param escalationsDigest over their sorted identifiers
     */
    record ReassertionPass(
            int pass, String scope, long progressed, long retrying, long escalations, String escalationsDigest)
            implements EvidenceItem {

        /** The scope of a pass that covered every scope of the deployment. */
        public static final String ALL = "ALL";

        @Override
        public EvidenceKind kind() {
            return EvidenceKind.REASSERTION;
        }

        @Override
        public String key() {
            return "pass/" + pass;
        }

        @Override
        public Submitter submitter() {
            return Submitter.TRANSACTIONS;
        }

        @Override
        public boolean acceptedIn(RecoveryPhase phase) {
            return phase == RecoveryPhase.REASSERTING;
        }
    }

    /** Something that was denied or refused and that nothing repairs automatically. */
    record Escalation(String id, String owner, String operation, String step, String reason) implements EvidenceItem {

        public String command() {
            return owner + ":" + operation + ":" + step;
        }

        @Override
        public EvidenceKind kind() {
            return EvidenceKind.ESCALATION;
        }

        @Override
        public String key() {
            return id;
        }

        @Override
        public Submitter submitter() {
            return Submitter.TRANSACTIONS;
        }

        @Override
        public boolean acceptedIn(RecoveryPhase phase) {
            return phase == RecoveryPhase.REASSERTING || reconciling(phase);
        }
    }

    /** That a later pass applied the step of an escalation, so that it no longer stands. It is never removed. */
    record EscalationResolution(String escalationId, int pass) implements EvidenceItem {

        @Override
        public EvidenceKind kind() {
            return EvidenceKind.ESCALATION;
        }

        @Override
        public String key() {
            return escalationId + "/resolved";
        }

        @Override
        public Submitter submitter() {
            return Submitter.TRANSACTIONS;
        }

        @Override
        public boolean acceptedIn(RecoveryPhase phase) {
            return phase == RecoveryPhase.REASSERTING;
        }
    }

    /** That a person looked at an escalation, and what they decided about it. */
    record EscalationReview(String escalationId, String disposition) implements EvidenceItem {

        @Override
        public EvidenceKind kind() {
            return EvidenceKind.ESCALATION;
        }

        @Override
        public String key() {
            return escalationId + "/review";
        }

        @Override
        public Submitter submitter() {
            return Submitter.OPERATOR;
        }

        @Override
        public boolean acceptedIn(RecoveryPhase phase) {
            return phase == RecoveryPhase.REASSERTING || reconciling(phase);
        }
    }
}
