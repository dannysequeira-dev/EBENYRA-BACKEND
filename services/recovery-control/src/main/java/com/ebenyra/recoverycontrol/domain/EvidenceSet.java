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

    /** A review names an escalation that exists. */
    public void requireReviewable(EvidenceItem item) {
        if (item instanceof EvidenceItem.EscalationReview review
                && items(EvidenceItem.Escalation.class)
                        .noneMatch(escalation -> escalation.id().equals(review.escalationId()))) {
            throw EvidenceItem.invalid("There is no such escalation to review");
        }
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
        List<String> raised = items(EvidenceItem.Escalation.class)
                .map(EvidenceItem.Escalation::id)
                .sorted()
                .toList();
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
        if (!items(EvidenceItem.Escalation.class).allMatch(escalation -> reviewed.contains(escalation.id()))) {
            throw incomplete("An escalation is not reviewed");
        }
        Map<String, EvidenceItem.Run> newestOfScope = items(EvidenceItem.Run.class)
                .collect(Collectors.toMap(
                        EvidenceItem.Run::scope, Function.identity(), (earlier, later) -> later, TreeMap::new));
        if (newestOfScope.isEmpty()) {
            throw incomplete("No reconciliation run checked the restored state");
        }
        Set<String> quarantined = items(EvidenceItem.Quarantine.class)
                .map(EvidenceItem.Quarantine::findingId)
                .collect(Collectors.toSet());
        for (EvidenceItem.Run run : newestOfScope.values()) {
            boolean resolved = run.status() == EvidenceItem.RunStatus.PASSED
                    || (run.status() == EvidenceItem.RunStatus.DISCREPANCIES
                            && quarantined.containsAll(run.findings()));
            if (!resolved) {
                throw incomplete("A newest run is " + run.status() + " with something unresolved");
            }
        }
    }

    private EvidenceItem.ReassertionPass lastPass() {
        EvidenceItem.ReassertionPass last = items(EvidenceItem.ReassertionPass.class)
                .max(Comparator.comparingInt(EvidenceItem.ReassertionPass::pass))
                .orElseThrow(() -> incomplete("Reassertion has reported no pass"));
        if (last.progressed() != 0) {
            throw incomplete("The last pass of reassertion still made progress");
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
