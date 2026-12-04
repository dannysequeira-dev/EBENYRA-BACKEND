package com.ebenyra.recoverycontrol.domain;

import com.ebenyra.platform.core.Digests;
import com.ebenyra.platform.core.Problem;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/**
 * All evidence of one incident: whether it is complete enough to be authorized, and the one document
 * whose digest the authorities sign.
 */
public record EvidenceSet(List<EvidenceEntry> entries) {

    public static final String TYPE = "ebenyra-recovery-evidence/1";

    public EvidenceSet {
        entries = List.copyOf(entries.stream()
                .sorted(Comparator.comparingLong(EvidenceEntry::logSequence))
                .toList());
    }

    /** The entry that is already kept under the same kind and key. */
    public Optional<EvidenceEntry> keptAs(EvidenceItem item) {
        return entries.stream()
                .filter(entry -> entry.evidence().item().kind() == item.kind()
                        && entry.evidence().item().key().equals(item.key()))
                .findFirst();
    }

    /** A review or a resolution names an escalation that exists. */
    public void requireReviewable(EvidenceItem item) {
        String named = item instanceof EvidenceItem.EscalationReview review
                ? review.escalationId()
                : item instanceof EvidenceItem.EscalationResolution resolution ? resolution.escalationId() : null;
        if (named != null
                && items(EvidenceItem.Escalation.class)
                        .noneMatch(escalation -> escalation.id().equals(named))) {
            throw EvidenceItem.invalid("There is no such escalation");
        }
    }

    /** The escalations that were raised and that no later pass superseded. */
    private List<EvidenceItem.Escalation> standing() {
        Set<String> resolved = items(EvidenceItem.EscalationResolution.class)
                .map(EvidenceItem.EscalationResolution::escalationId)
                .collect(Collectors.toSet());
        return items(EvidenceItem.Escalation.class)
                .filter(escalation -> !resolved.contains(escalation.id()))
                .toList();
    }

    private <T extends EvidenceItem> Stream<T> items(Class<T> type) {
        return entries.stream()
                .map(entry -> entry.evidence().item())
                .filter(type::isInstance)
                .map(type::cast);
    }

    /**
     * Reassertion ends with a pass that applied nothing and lists exactly the escalations that stand.
     */
    public void requireReassertionFinished() {
        EvidenceItem.ReassertionPass last = lastPass();
        List<String> raised =
                standing().stream().map(EvidenceItem.Escalation::id).sorted().toList();
        if (last.escalations() != raised.size() || !last.escalationsDigest().equals(digestOfLines(raised.stream()))) {
            throw incomplete("The last pass does not list the escalations that were raised");
        }
        requireEveryRefusalEscalated();
    }

    /**
     * Nothing may be missing or unresolved: a finished reassertion, every refused step escalated,
     * every escalation reviewed, at least one run, and for every scope a newest run that passed or
     * whose every finding is quarantined. A run that failed or could not conclude never counts.
     */
    public void requireEligible() {
        lastPass();
        requireEveryRefusalEscalated();
        Set<String> reviewed = items(EvidenceItem.EscalationReview.class)
                .map(EvidenceItem.EscalationReview::escalationId)
                .collect(Collectors.toSet());
        if (!standing().stream().allMatch(escalation -> reviewed.contains(escalation.id()))) {
            throw incomplete("An escalation is not reviewed");
        }
        Map<String, EvidenceItem.Run> newestOfScope = items(EvidenceItem.Run.class)
                .collect(Collectors.toMap(
                        EvidenceItem.Run::scope, Function.identity(), (earlier, later) -> later, TreeMap::new));
        if (newestOfScope.isEmpty()) {
            throw incomplete("No reconciliation run checked the restored state");
        }
        Map<String, EvidenceItem.Quarantine> quarantined = items(EvidenceItem.Quarantine.class)
                .collect(Collectors.toMap(
                        EvidenceItem.Quarantine::findingId, Function.identity(), (first, second) -> first));
        for (EvidenceItem.Run run : newestOfScope.values()) {
            if (run.status() == EvidenceItem.RunStatus.PASSED) {
                continue;
            }
            if (run.status() != EvidenceItem.RunStatus.DISCREPANCIES) {
                throw incomplete("A newest run is " + run.status() + " with something unresolved");
            }
            for (EvidenceItem.Run.Finding finding : run.findings()) {
                if (!resolvedByQuarantine(finding, quarantined.get(finding.id()))) {
                    throw incomplete("A newest run is DISCREPANCIES and finding " + finding.id() + " (" + finding.kind()
                            + ") is not resolved by a quarantine that equals its proposal");
                }
            }
        }
    }

    /** A quarantine resolves a finding only when it is exactly the one that Reconciliation proposed for it. */
    private static boolean resolvedByQuarantine(EvidenceItem.Run.Finding finding, EvidenceItem.Quarantine quarantine) {
        return !finding.proposal().equals(EvidenceItem.Run.NO_PROPOSAL)
                && quarantine != null
                && quarantine.proposal().equals(finding.proposal());
    }

    /**
     * A quarantine names a finding that a kept run states, and equals the proposal of that run for it. A finding
     * with no proposal (a lost effect of an operation that succeeded, a duplicate settlement, a money mismatch)
     * cannot be quarantined at all. Nothing is quarantined for an identifier that no run names.
     */
    public void requireQuarantinable(EvidenceItem item) {
        if (!(item instanceof EvidenceItem.Quarantine quarantine)) {
            return;
        }
        EvidenceItem.Run.Finding finding = items(EvidenceItem.Run.class)
                .flatMap(run -> run.findings().stream())
                .filter(candidate -> candidate.id().equals(quarantine.findingId()))
                .findFirst()
                .orElseThrow(() -> Problem.conflict("QUARANTINE_WITHOUT_FINDING", "No kept run names this finding"));
        if (finding.proposal().equals(EvidenceItem.Run.NO_PROPOSAL)) {
            throw Problem.conflict("QUARANTINE_NOT_ALLOWED", "No quarantine can resolve a finding of this kind");
        }
        if (!finding.proposal().equals(quarantine.proposal())) {
            throw Problem.conflict(
                    "QUARANTINE_MISMATCH", "The quarantine is not the one that the run proposed for the finding");
        }
    }

    private EvidenceItem.ReassertionPass lastPass() {
        EvidenceItem.ReassertionPass last = items(EvidenceItem.ReassertionPass.class)
                .max(Comparator.comparingInt(EvidenceItem.ReassertionPass::pass))
                .orElseThrow(() -> incomplete("Reassertion has reported no pass"));
        if (last.progressed() != 0) {
            throw incomplete("The last pass of reassertion still made progress");
        }
        if (last.retrying() != 0) {
            throw incomplete("The last pass of reassertion still has steps to retry");
        }
        // A pass over one scope says nothing of the others: only a pass that covered the whole deployment ends
        // reassertion.
        if (!last.scope().equals(EvidenceItem.ReassertionPass.ALL)) {
            throw incomplete("The last pass of reassertion covered only the scope " + last.scope());
        }
        return last;
    }

    private void requireEveryRefusalEscalated() {
        Set<String> escalated = items(EvidenceItem.Escalation.class)
                .map(EvidenceItem.Escalation::command)
                .collect(Collectors.toSet());
        Set<String> applied = items(EvidenceItem.ReassertionStep.class)
                .filter(step -> step.outcome() != EvidenceItem.ReassertionStep.Outcome.ESCALATED)
                .map(EvidenceItem.ReassertionStep::command)
                .collect(Collectors.toSet());
        boolean covered = items(EvidenceItem.ReassertionStep.class)
                .filter(step -> step.outcome() == EvidenceItem.ReassertionStep.Outcome.ESCALATED)
                .map(EvidenceItem.ReassertionStep::command)
                .allMatch(command -> escalated.contains(command) || applied.contains(command));
        if (!covered) {
            throw incomplete("A refused step of reassertion was not escalated");
        }
    }

    /**
     * The document that is hashed. It names the incident, what was restored, the runs, and digests of
     * everything else, so that an authority can compute the digest again from the kept items.
     */
    public String document(UUID incident, RecoveryEpoch epoch, RestoreDeclaration declared, String controlHead) {
        StringBuilder text = new StringBuilder(TYPE).append('\n');
        line(text, "incident", incident.toString());
        line(text, "epoch", Long.toString(epoch.value()));
        line(text, "checkpoint-sequence", Long.toString(declared.checkpoint().value()));
        line(text, "checkpoint-digest", declared.checkpointDigest());
        line(text, "restored-services", declared.restoredText());
        line(text, "control-head-at-freeze", controlHead);
        items(EvidenceItem.Run.class)
                .sorted(Comparator.comparing(EvidenceItem.Run::scope).thenComparing(EvidenceItem.Run::runId))
                .forEach(run -> line(
                        text,
                        "run",
                        String.join(
                                ":",
                                run.scope(),
                                run.runId(),
                                "RECOVERY",
                                Long.toString(epoch.value()),
                                run.status().name(),
                                run.runDigest())));
        line(
                text,
                "quarantine",
                digestOfLines(items(EvidenceItem.Quarantine.class)
                        .map(item -> String.join(
                                ":",
                                item.category(),
                                item.subject(),
                                item.expectedOperation(),
                                item.intentHash(),
                                item.findingId()))
                        .sorted()));
        line(
                text,
                "reassertion",
                digestOfLines(items(EvidenceItem.ReassertionStep.class)
                        .map(step -> step.command() + ":" + step.outcome())
                        .sorted()));
        List<String> escalations = items(EvidenceItem.Escalation.class)
                .map(item -> item.id() + ":" + item.command() + ":" + item.reason())
                .sorted()
                .toList();
        line(text, "escalations", escalations.size() + ":" + digestOfLines(escalations.stream()));
        line(
                text,
                "resolved-escalations",
                digestOfLines(items(EvidenceItem.EscalationResolution.class)
                        .map(EvidenceItem.EscalationResolution::escalationId)
                        .sorted()));
        line(
                text,
                "items",
                digestOfLines(entries.stream()
                        .map(entry -> entry.evidence().item().kind() + ":"
                                + entry.evidence().item().key() + ":"
                                + entry.evidence().digest())
                        .sorted()));
        return text.toString();
    }

    public String digest(UUID incident, RecoveryEpoch epoch, RestoreDeclaration declared, String controlHead) {
        return Digests.sha256Hex(document(incident, epoch, declared, controlHead));
    }

    private static void line(StringBuilder text, String name, String value) {
        text.append(name).append('=').append(value).append('\n');
    }

    /** SHA-256 of the lines joined by line feeds. */
    public static String digestOfLines(Stream<String> lines) {
        return Digests.sha256Hex(lines.collect(Collectors.joining("\n")));
    }

    private static Problem incomplete(String why) {
        return Problem.conflict("EVIDENCE_INCOMPLETE", why);
    }
}
