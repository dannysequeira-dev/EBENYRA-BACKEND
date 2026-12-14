package com.ebenyra.recoverycontrol.domain;

import com.ebenyra.common.domain.exceptions.Problem;
import com.ebenyra.common.domain.identity.Digests;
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
 * The evidence of one incident, or the part of it that one decision needs: whether it is complete enough to be
 * authorized, and the one document whose digest the authorities sign.
 *
 * <p>An entry holds what a statement says and its digest, never the statement, and a run holds only the number of its
 * findings. Deciding therefore never parses a kept statement again; the findings of the one run that a decision names
 * come through {@link RunFindings}.
 *
 * @param findings where the findings of a run are read; when {@code null}, from the runs themselves, as when every
 *     statement was parsed in full
 * @param limitBreaches how many times a limit on the evidence of this incident was exceeded. One makes the incident
 *     ineligible for good, so that dropping the refused evidence never lets it pass
 * @param tickets the highest run ticket issued for each scope of the incident; {@code null} when the set was built
 *     without consulting the tickets (a test or a binding, which never decides eligibility from it). A set that
 *     decides eligibility always carries them, and then a scope with a run but no ticket does not pass either
 */
public record EvidenceSet(
        List<EvidenceEntry> entries,
        RunFindings findings,
        long limitBreaches,
        Map<String, Long> tickets,
        List<Lift> lifts) {

    /**
     * An authorized lift of a quarantine as the evidence of the incident sees it (ADR-021). It is never parsed from a
     * statement here: the summary holds these columns.
     *
     * @param applied Transactions stated that it recorded the lift in its own database
     */
    public record Lift(String findingId, String requestDigest, String authorizationDigest, boolean applied) {

        String line() {
            return String.join(":", findingId, requestDigest, authorizationDigest);
        }
    }

    /**
     * The type of the document. A declared scope list adds one line ({@code scopes}) and nothing else changes, so a
     * document of an incident without a list is the same bytes as before.
     */
    public static final String TYPE = "ebenyra-recovery-evidence/1";

    /** The digest of no line at all: of a pass that began with no operation, and of a run that read none. */
    public static final String EMPTY_DIGEST = Digests.sha256Hex("");

    /** The reason of an escalation of an unfinished operation starts with this (ADR-024, D5). */
    public static final String UNFINISHED_PREFIX = "UNFINISHED_";

    public EvidenceSet {
        entries = List.copyOf(entries.stream()
                .sorted(Comparator.comparingLong(EvidenceEntry::logSequence))
                .toList());
        findings = findings == null ? inMemory(entries) : findings;
        tickets = tickets == null ? null : Map.copyOf(tickets);
        lifts = lifts == null ? List.of() : List.copyOf(lifts);
    }

    /** Without lifts: what every incident that never lifted a quarantine is. */
    public EvidenceSet(
            List<EvidenceEntry> entries, RunFindings findings, long limitBreaches, Map<String, Long> tickets) {
        this(entries, findings, limitBreaches, tickets, List.of());
    }

    /** The same evidence with the lifts that were authorized in the incident. */
    public EvidenceSet withLifts(List<Lift> authorized) {
        return new EvidenceSet(entries, findings, limitBreaches, tickets, authorized);
    }

    /** Without the tickets: the run tickets are not consulted. */
    public EvidenceSet(List<EvidenceEntry> entries, RunFindings findings, long limitBreaches) {
        this(entries, findings, limitBreaches, null);
    }

    /** Every statement parsed in full, without a limit breach: what a test or a binding builds. */
    public EvidenceSet(List<EvidenceEntry> entries) {
        this(entries, null, 0, null);
    }

    /**
     * Every scope with a ticket or a run has a newest kept run whose sequence is the highest ticket issued for it.
     * A ticket above the newest kept run is a run that was begun and never kept: still running, refused, lost to a
     * crash, or refused over a limit whose own record failed to write. It may have found something, so the incident is
     * not eligible while it is outstanding.
     */
    private void requireNoRunOutstanding() {
        if (tickets == null) {
            return;
        }
        Map<String, EvidenceItem.Run> newestOfScope = newestRunOfScope();
        Set<String> scopes = new java.util.TreeSet<>(tickets.keySet());
        items(EvidenceItem.Run.class)
                .filter(run -> !run.legacy())
                .map(EvidenceItem.Run::scope)
                .forEach(scopes::add);
        for (String scope : scopes) {
            EvidenceItem.Run newest = newestOfScope.get(scope);
            Long highest = tickets.get(scope);
            if (newest == null || highest == null || newest.runSequence() != highest) {
                throw incomplete("A run is still outstanding for scope " + scope + ": the highest ticket issued is "
                        + (highest == null ? "none" : highest.toString()) + " and the newest kept run holds "
                        + (newest == null ? "none" : Long.toString(newest.runSequence())));
            }
        }
    }

    private static RunFindings inMemory(List<EvidenceEntry> entries) {
        return new RunFindings() {
            @Override
            public List<EvidenceItem.Run.Finding> of(EvidenceItem.Run run) {
                return run.findings();
            }

            @Override
            public Optional<EvidenceItem.Run.Finding> find(EvidenceItem.Run run, String findingId) {
                return run.findings().stream()
                        .filter(candidate -> candidate.id().equals(findingId))
                        .findFirst();
            }

            @Override
            public Set<String> runsNaming(String findingId) {
                return entries.stream()
                        .map(EvidenceEntry::item)
                        .filter(EvidenceItem.Run.class::isInstance)
                        .map(EvidenceItem.Run.class::cast)
                        .filter(run -> run.findings().stream()
                                .anyMatch(candidate -> candidate.id().equals(findingId)))
                        .map(EvidenceItem.Run::key)
                        .collect(Collectors.toSet());
            }
        };
    }

    /**
     * The newest run of each scope is the one with the highest run sequence, never the one that arrived last. A legacy
     * run states no sequence and is never the newest.
     */
    private Map<String, EvidenceItem.Run> newestRunOfScope() {
        return items(EvidenceItem.Run.class)
                .filter(run -> !run.legacy())
                .collect(Collectors.toMap(
                        EvidenceItem.Run::scope,
                        Function.identity(),
                        (first, second) -> first.runSequence() >= second.runSequence() ? first : second,
                        TreeMap::new));
    }

    /** The epoch that the statement of a run is bound to. */
    private Optional<RecoveryEpoch> epochOf(EvidenceItem.Run run) {
        return entries.stream()
                .filter(entry -> entry.item().equals(run))
                .map(EvidenceEntry::epoch)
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
        // The escalation of an unfinished operation stops standing only when a later pass records the operation as
        // ended: a resolution is kept only with that record, so that nothing else can clear it (ADR-024, D5).
        if (item instanceof EvidenceItem.EscalationResolution resolution) {
            items(EvidenceItem.Escalation.class)
                    .filter(escalation -> escalation.id().equals(resolution.escalationId()))
                    .filter(escalation -> escalation.reason().startsWith(UNFINISHED_PREFIX))
                    .findFirst()
                    .ifPresent(escalation -> {
                        boolean ended = items(EvidenceItem.ReassertionOperation.class)
                                .anyMatch(operation -> operation.operation().equals(escalation.operation())
                                        && operation.pass() == resolution.pass()
                                        && operation.terminal());
                        if (!ended) {
                            throw Problem.conflict(
                                    "ESCALATION_NOT_RESOLVED",
                                    "The escalation of the unfinished operation " + escalation.operation()
                                            + " is superseded only by a pass that records the operation as finished"
                                            + " or rejected");
                        }
                    });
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
                .map(EvidenceEntry::item)
                .filter(type::isInstance)
                .map(type::cast);
    }

    /**
     * Reassertion ends with a pass that applied nothing and lists exactly the escalations that stand. Without a
     * declared restore no operation is required to have been examined.
     */
    public void requireReassertionFinished() {
        requireReassertionFinished(null);
    }

    /**
     * Reassertion is not finished merely because no recorded step remains: with a declared restore the last pass must
     * also show that every operation that was unfinished was examined (see {@link #requireExamined}).
     */
    public void requireReassertionFinished(RestoreDeclaration declared) {
        EvidenceItem.ReassertionPass last = lastPass();
        List<String> raised =
                standing().stream().map(EvidenceItem.Escalation::id).sorted().toList();
        if (last.escalations() != raised.size() || !last.escalationsDigest().equals(digestOfLines(raised.stream()))) {
            throw incomplete("The last pass does not list the escalations that were raised");
        }
        requireEveryRefusalEscalated();
        if (declared != null) {
            requireExamined(last);
        }
    }

    /**
     * The last pass is a {@code pass/2} that examined every operation it began with, and its kept
     * {@code operation/1} statements are exactly those: they recompute the inventory digest, none is uncertain, none
     * disagrees with the count of operations that are left, and every operation that Transactions raises an escalation
     * for has one standing. A {@code pass/1} says nothing of operations: it is refused here, never read as a pass
     * that examined them.
     */
    private void requireExamined(EvidenceItem.ReassertionPass last) {
        EvidenceItem.ReassertionPass.Examination examination = last.examination();
        if (examination == null) {
            throw incomplete("The last pass is ebenyra-recovery-reassertion-pass/1, which states no inventory of the"
                    + " operations that were unfinished: with a declared restore it is incomplete, and it is never"
                    + " read as a pass that examined them");
        }
        if (!examination.complete()) {
            throw incomplete("The last pass examined " + examination.examined() + " of the "
                    + examination.inventoryCount() + " operations that it began with");
        }
        List<EvidenceItem.ReassertionOperation> operations = operationsOf(last);
        if (operations.size() != examination.inventoryCount()) {
            throw incomplete("The last pass states an inventory of " + examination.inventoryCount()
                    + " operations and the control plane holds " + operations.size() + " statements of them");
        }
        String recomputed = digestOfLines(
                operations.stream().map(EvidenceItem.ReassertionOperation::line).sorted());
        if (!recomputed.equals(examination.inventoryDigest())) {
            throw incomplete("The operations that the last pass states do not recompute its inventory digest");
        }
        operations.stream()
                .filter(operation ->
                        operation.operationClass() == EvidenceItem.ReassertionOperation.OperationClass.UNCERTAIN)
                .findFirst()
                .ifPresent(operation -> {
                    throw incomplete("The operation " + operation.operation()
                            + " is still uncertain: its owner gave no answer in the last pass");
                });
        // A pass that finished, rejected or advanced an operation changed something, so it is not the quiet pass that
        // ends reassertion: the pass that follows it states the operations as they now stand.
        operations.stream()
                .filter(operation ->
                        operation.terminal() || !operation.stepAfter().equals(operation.stepBefore()))
                .map(EvidenceItem.ReassertionOperation::operation)
                .sorted()
                .findFirst()
                .ifPresent(operation -> {
                    throw incomplete("The last pass still moved the operation " + operation
                            + ": a pass that changed something is followed by one that finds it quiet");
                });
        long unfinished =
                operations.stream().filter(operation -> !operation.terminal()).count();
        if (examination.unfinishedAfter() != unfinished) {
            throw incomplete("The last pass states " + examination.unfinishedAfter()
                    + " operations left unfinished and its operations leave " + unfinished);
        }
        Set<String> escalated =
                standing().stream().map(EvidenceItem.Escalation::operation).collect(Collectors.toSet());
        operations.stream()
                .filter(operation ->
                        !operation.terminal() && operation.operationClass().escalates())
                .filter(operation -> !escalated.contains(operation.operation()))
                .findFirst()
                .ifPresent(operation -> {
                    throw incomplete("The unfinished operation " + operation.operation() + " ("
                            + operation.operationClass() + ") has no escalation that stands");
                });
    }

    private List<EvidenceItem.ReassertionOperation> operationsOf(EvidenceItem.ReassertionPass pass) {
        return items(EvidenceItem.ReassertionOperation.class)
                .filter(operation -> operation.pass() == pass.pass())
                .toList();
    }

    /**
     * The operations that the last pass left unfinished, by scope, as the sorted identifiers. Empty for a
     * {@code pass/1}, which says nothing of operations.
     */
    private Map<String, List<String>> unfinishedByScope(EvidenceItem.ReassertionPass last) {
        if (last.examination() == null) {
            return Map.of();
        }
        return operationsOf(last).stream()
                .filter(operation -> !operation.terminal())
                .collect(Collectors.groupingBy(
                        EvidenceItem.ReassertionOperation::scope,
                        TreeMap::new,
                        Collectors.collectingAndThen(
                                Collectors.mapping(EvidenceItem.ReassertionOperation::operation, Collectors.toList()),
                                ids -> ids.stream().sorted().toList())));
    }

    /**
     * For every scope, the newest run read exactly the pending operations that the last pass left unfinished in it:
     * a run that read others, or none that it states, or that is a {@code run/2} (which states none), is incomplete.
     * A scope that the last pass left operations in and that no run covers is incomplete too.
     */
    private void requireRunsReadThePendingOperations(
            EvidenceItem.ReassertionPass last, Map<String, EvidenceItem.Run> newestOfScope) {
        Map<String, List<String>> unfinished = unfinishedByScope(last);
        Set<String> scopes = new java.util.TreeSet<>(newestOfScope.keySet());
        scopes.addAll(unfinished.keySet());
        for (String scope : scopes) {
            List<String> expected = unfinished.getOrDefault(scope, List.of());
            EvidenceItem.Run run = newestOfScope.get(scope);
            if (run == null) {
                throw incomplete("No run covers the scope " + scope + ", in which the last pass left " + expected.size()
                        + " operations unfinished");
            }
            if (run.pending() == null) {
                throw incomplete("The newest run of the scope " + scope + " is ebenyra-recovery-run/2, which states no"
                        + " pending operations: with a declared restore it is incomplete, and it is never read as a"
                        + " run that read them");
            }
            if (run.pending().count() != expected.size()
                    || !run.pending().digest().equals(digestOfLines(expected.stream()))) {
                throw incomplete("The newest run of the scope " + scope + " read "
                        + run.pending().count()
                        + " pending operations and the last pass left " + expected.size() + " unfinished in it, or"
                        + " they are not the same operations");
            }
        }
    }

    /**
     * The escalation of an unfinished operation is never cleared by a review (ADR-024, D5): it stops standing only
     * when a later pass records the operation as ended.
     */
    private void requireNoUnfinishedEscalation() {
        standing().stream()
                .filter(escalation -> escalation.reason().startsWith(UNFINISHED_PREFIX))
                .sorted(Comparator.comparing(EvidenceItem.Escalation::id))
                .findFirst()
                .ifPresent(escalation -> {
                    throw incomplete("The operation " + escalation.operation() + " is escalated as unfinished ("
                            + escalation.reason() + "): a review never clears it, only a later pass that records it"
                            + " finished or rejected");
                });
    }

    /** An operation that the last pass left unfinished keeps the incident from being authorized, however reviewed. */
    private void requireNoOperationUnfinished(EvidenceItem.ReassertionPass last) {
        // The same when the escalation of the operation was raised under another reason first, and when the operation
        // is left as it is (quarantined or blocked), which Transactions does not escalate.
        unfinishedByScope(last).values().stream()
                .flatMap(List::stream)
                .sorted()
                .findFirst()
                .ifPresent(operation -> {
                    throw incomplete("The last pass left the operation " + operation + " unfinished");
                });
    }

    /**
     * Eligibility when no scope list was declared: the scopes that have a run are the scopes that count. A scope that
     * nobody ran is then not seen (known limit N3). The control plane itself calls the overload that knows the
     * declaration.
     */
    public void requireEligible() {
        requireEligible(null, null);
    }

    /**
     * Nothing may be missing or unresolved: a finished reassertion, every refused step escalated,
     * every escalation reviewed, at least one run, and for every scope a newest run that passed or
     * whose every finding is quarantined. A run that failed or could not conclude never counts.
     *
     * <p>When the restore declared a scope list, every scope in it also needs a newest run (by run sequence) that
     * counts: a legacy run does not, and neither does a run that checked another checkpoint or was stated under
     * another epoch. A run of a scope outside the list is never accepted. The list is what the operator declared, not
     * what exists, so a declared list does not close N3.
     *
     * @param declared the declared restore, or {@code null} to apply no scope rule
     * @param epoch the epoch of the incident, which the runs that count are bound to
     */
    public void requireEligible(RestoreDeclaration declared, RecoveryEpoch epoch) {
        if (limitBreaches > 0) {
            throw Problem.conflict(
                    "EVIDENCE_LIMIT",
                    "A limit on the evidence of this incident was exceeded and the refused evidence is not kept: the"
                            + " incident cannot be authorized, start a new incident");
        }
        requireEveryLiftApplied();
        EvidenceItem.ReassertionPass last = lastPass();
        if (declared != null) {
            requireExamined(last);
        }
        requireEveryRefusalEscalated();
        requireNoUnfinishedEscalation();
        Set<String> reviewed = items(EvidenceItem.EscalationReview.class)
                .map(EvidenceItem.EscalationReview::escalationId)
                .collect(Collectors.toSet());
        if (!standing().stream().allMatch(escalation -> reviewed.contains(escalation.id()))) {
            throw incomplete("An escalation is not reviewed");
        }
        if (declared != null && declared.restrictsScopes()) {
            requireDeclaredScopesExamined(declared, epoch);
        }
        requireNoRunOutstanding();
        // A manifest that states no scope at all, and nothing else that names one, leaves no scope to run: the empty
        // set
        // passes. (The set that the manifest states is what the backup held; see the limits in ADR-022.)
        boolean noScopeExists = declared != null
                && declared.hasExpectedScopes()
                && declared.requiredScopes().isEmpty();
        if (!noScopeExists && items(EvidenceItem.Run.class).findAny().isEmpty()) {
            throw incomplete("No reconciliation run checked the restored state");
        }
        Map<String, EvidenceItem.Run> newestOfScope = newestRunOfScope();
        // A scope that only a legacy run covers has no run that counts: that statement says nothing of what it left
        // unexamined, and no ticket ever ordered it.
        for (String scope :
                items(EvidenceItem.Run.class).map(EvidenceItem.Run::scope).collect(Collectors.toSet())) {
            if (!newestOfScope.containsKey(scope)) {
                throw incomplete("Only a legacy run (ebenyra-recovery-run/1) covers the scope " + scope
                        + ", and a legacy run never counts");
            }
        }
        if (declared != null) {
            requireRunsReadThePendingOperations(last, newestOfScope);
        }
        requireNoOperationUnfinished(last);
        Map<String, EvidenceItem.Quarantine> quarantined = items(EvidenceItem.Quarantine.class)
                .collect(Collectors.toMap(
                        EvidenceItem.Quarantine::findingId, Function.identity(), (first, second) -> first));
        // A quarantine that Transactions never applied isolates nothing, whichever run it was kept for.
        Map<String, String> applied = items(EvidenceItem.QuarantineApplied.class)
                .collect(Collectors.toMap(
                        EvidenceItem.QuarantineApplied::findingId,
                        EvidenceItem.QuarantineApplied::proposal,
                        (first, second) -> first));
        for (EvidenceItem.Quarantine kept : quarantined.values()) {
            if (!kept.proposal().equals(applied.get(kept.findingId()))) {
                throw incomplete("The quarantine of finding " + kept.findingId()
                        + " was kept and Transactions did not state that it applied it");
            }
        }
        for (EvidenceItem.Run run : newestOfScope.values()) {
            if (run.status() == EvidenceItem.RunStatus.PASSED) {
                continue;
            }
            if (run.status() != EvidenceItem.RunStatus.DISCREPANCIES) {
                throw incomplete("A newest run is " + run.status() + " with something unresolved");
            }
            List<EvidenceItem.Run.Finding> stated = findings.of(run);
            if (stated.size() != run.findingCount()) {
                throw incomplete("The findings recorded for the run " + run.key() + " are not the " + run.findingCount()
                        + " that it states");
            }
            for (EvidenceItem.Run.Finding finding : stated) {
                if (!resolvedByQuarantine(run, finding, quarantined.get(finding.id()))) {
                    throw incomplete("A newest run is DISCREPANCIES and finding " + finding.id() + " (" + finding.kind()
                            + ") is not resolved by a quarantine that equals its proposal");
                }
            }
        }
    }

    /**
     * Every declared scope has a newest run that counts for the declared checkpoint and the epoch of the incident, and
     * no run exists for another scope. Each failure is a refusal of its own so that an operator can tell a scope that
     * nobody ran from a scope whose run no longer counts.
     */
    private void requireDeclaredScopesExamined(RestoreDeclaration declared, RecoveryEpoch epoch) {
        // The expected scopes of the manifests and the declared ones: a declaration adds to the first and never
        // removes.
        Set<String> declaredScopes = declared.requiredScopes();
        items(EvidenceItem.Run.class)
                .map(EvidenceItem.Run::scope)
                .filter(scope -> !declaredScopes.contains(scope))
                .sorted()
                .findFirst()
                .ifPresent(scope -> {
                    throw scopeUnexpected(scope);
                });
        Map<String, EvidenceItem.Run> newestOfScope = newestRunOfScope();
        for (String scope : declaredScopes) {
            EvidenceItem.Run newest = newestOfScope.get(scope);
            if (newest == null) {
                throw notExamined("No run that counts examined the required scope " + scope);
            }
            if (!newest.checkpoint().equals(declared.checkpoint())) {
                throw notExamined("The newest run of the required scope " + scope
                        + " checked another checkpoint than the declared one, so it is stale");
            }
            if (!epochOf(newest).map(epoch::equals).orElse(false)) {
                throw notExamined("The newest run of the required scope " + scope
                        + " was stated under another epoch than that of the incident, so it is stale");
            }
        }
    }

    /**
     * A lift that was authorized and that Transactions did not state as applied is an interruption that nothing
     * repairs by itself: the incident is not frozen, and an authorization is not given, while one is open.
     */
    private void requireEveryLiftApplied() {
        lifts.stream()
                .filter(lift -> !lift.applied())
                .map(Lift::findingId)
                .sorted()
                .findFirst()
                .ifPresent(finding -> {
                    throw Problem.conflict(
                            "LIFT_NOT_APPLIED",
                            "The lift of finding " + finding + " was authorized and Transactions did not state that it"
                                    + " applied it");
                });
    }

    /**
     * The one run that a lift of a quarantine of {@code scope} rests on: the newest run of the scope in this incident
     * and epoch, with a ticket and nothing outstanding, that checked the declared checkpoint, read the pending
     * operations, examined every wallet, found nothing ({@code PASSED}), and was kept after the quarantine was
     * applied. Finding identifiers change from run to run, so a run that no longer finds a finding cannot be matched to
     * it by identifier: {@code PASSED} is the only thing that can show that the original finding is resolved. The
     * consequence is that any unrelated finding in the scope keeps a lift from being requested.
     *
     * @param afterLogSequence the control log entry of the statement that the quarantine was applied, when it was
     *     applied in this incident, so that a run that is older than it is no basis; 0 for an earlier incident
     */
    public EvidenceItem.Run liftBasis(
            String scope, RestoreDeclaration declared, RecoveryEpoch epoch, long afterLogSequence) {
        if (tickets == null) {
            throw stale("The tickets of the incident are needed to judge a lift");
        }
        EvidenceItem.Run newest = newestRunOfScope().get(scope);
        Long highest = tickets.get(scope);
        if (newest == null) {
            throw stale("No run of the scope " + scope + " that counts was kept in this incident");
        }
        if (highest == null || newest.runSequence() != highest) {
            throw stale("A run of the scope " + scope + " is still outstanding: the highest ticket is "
                    + (highest == null ? "none" : highest.toString()) + " and the newest kept run holds "
                    + newest.runSequence());
        }
        if (newest.status() != EvidenceItem.RunStatus.PASSED) {
            throw Problem.conflict(
                    "LIFT_BASIS_NOT_PASSED",
                    "The newest run of the scope " + scope + " is " + newest.status()
                            + ": only a run that passed shows that the original finding is resolved");
        }
        if (!newest.checkpoint().equals(declared.checkpoint())) {
            throw stale("The newest run of the scope " + scope + " checked another checkpoint than the declared one");
        }
        EvidenceEntry kept = entries.stream()
                .filter(entry -> entry.item().equals(newest))
                .findFirst()
                .orElseThrow(() -> stale("The newest run is not kept"));
        if (!kept.epoch().equals(epoch)) {
            throw stale("The newest run of the scope " + scope
                    + " was stated under another epoch than that of the incident");
        }
        if (newest.pending() == null) {
            throw stale("The newest run of the scope " + scope + " states no pending operations (it is not a run/3)");
        }
        if (kept.logSequence() <= afterLogSequence) {
            throw stale("The newest run of the scope " + scope + " is older than the application of the quarantine");
        }
        return newest;
    }

    private static Problem stale(String why) {
        return Problem.conflict("LIFT_BASIS_STALE", why);
    }

    /** A run for a scope that the restore did not declare. */
    public static Problem scopeUnexpected(String scope) {
        return Problem.conflict(
                "SCOPE_UNEXPECTED", "The scope " + scope + " is not among the scopes that the restore requires");
    }

    private static Problem notExamined(String why) {
        return Problem.conflict("SCOPE_NOT_EXAMINED", why);
    }

    /** A quarantine resolves a finding only when it is exactly the one that Reconciliation proposed for it. */
    private static boolean resolvedByQuarantine(
            EvidenceItem.Run run, EvidenceItem.Run.Finding finding, EvidenceItem.Quarantine quarantine) {
        return !finding.proposal().equals(EvidenceItem.Run.NO_PROPOSAL)
                && quarantine != null
                && quarantine.scope().equals(run.scope())
                && quarantine.proposal().equals(finding.proposal());
    }

    /**
     * A quarantine names a finding of the newest run of its scope, and that run has discrepancies: a finding of an
     * older run, or of a run that failed or could not conclude, resolves nothing. It equals the proposal of that run
     * for the finding and states the scope of that run. A finding with no proposal (a lost effect of an operation
     * that succeeded, a duplicate settlement, a money mismatch) cannot be quarantined at all. Nothing is quarantined
     * for an identifier that no run names, and no subject has two different quarantines.
     *
     * <p>A statement that Transactions applied a quarantine names a quarantine that is kept and equals it.
     */
    public void requireQuarantinable(EvidenceItem item) {
        if (item instanceof EvidenceItem.QuarantineApplied applied) {
            boolean kept = items(EvidenceItem.Quarantine.class)
                    .anyMatch(quarantine -> quarantine.findingId().equals(applied.findingId())
                            && quarantine.proposal().equals(applied.proposal()));
            if (!kept) {
                throw Problem.conflict(
                        "QUARANTINE_NOT_KEPT", "No kept quarantine equals the one that Transactions says it applied");
            }
            return;
        }
        if (!(item instanceof EvidenceItem.Quarantine quarantine)) {
            return;
        }
        Set<String> namingKeys = findings.runsNaming(quarantine.findingId());
        List<EvidenceItem.Run> naming = items(EvidenceItem.Run.class)
                .filter(run -> namingKeys.contains(run.key()))
                .toList();
        if (naming.isEmpty()) {
            throw Problem.conflict("QUARANTINE_WITHOUT_FINDING", "No kept run names this finding");
        }
        Map<String, EvidenceItem.Run> newestOfScope = newestRunOfScope();
        EvidenceItem.Run run = naming.stream()
                .filter(candidate -> candidate.equals(newestOfScope.get(candidate.scope()))
                        && candidate.status() == EvidenceItem.RunStatus.DISCREPANCIES)
                .findFirst()
                .orElseThrow(() -> Problem.conflict(
                        "QUARANTINE_NOT_CURRENT",
                        "Only a finding of the newest run of its scope, with discrepancies, can be quarantined"));
        EvidenceItem.Run.Finding finding = findings.find(run, quarantine.findingId())
                .orElseThrow(() -> incomplete("The finding of a run is not recorded"));
        if (finding.proposal().equals(EvidenceItem.Run.NO_PROPOSAL)) {
            throw Problem.conflict("QUARANTINE_NOT_ALLOWED", "No quarantine can resolve a finding of this kind");
        }
        if (!run.scope().equals(quarantine.scope())) {
            throw Problem.conflict("QUARANTINE_MISMATCH", "The quarantine states another scope than the run");
        }
        if (!finding.proposal().equals(quarantine.proposal())) {
            throw Problem.conflict(
                    "QUARANTINE_MISMATCH", "The quarantine is not the one that the run proposed for the finding");
        }
        boolean contradicts = items(EvidenceItem.Quarantine.class)
                .anyMatch(kept -> !kept.findingId().equals(quarantine.findingId())
                        && kept.subject().equals(quarantine.subject())
                        && !kept.proposal().equals(quarantine.proposal()));
        if (contradicts) {
            throw Problem.conflict(
                    "QUARANTINE_CONFLICT",
                    "This subject is already quarantined with another expected operation or intent");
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
        // Only a declared list is a line, so that the document of every other incident is byte for byte as before.
        if (declared.scopesDeclared()) {
            line(text, "scopes", declared.scopesText());
        }
        // Only when a manifest of the third format is involved, so that the document of a restore that none touches is
        // byte for byte as before.
        if (declared.hasExpectedScopes()) {
            line(text, "expected-scopes", declared.expectedScopesText());
            line(text, "coverage", declared.coverage().name());
        }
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
        // Only when such statements exist, so that the document of an incident without them is byte for byte as before.
        List<String> inventories = items(EvidenceItem.ReassertionPass.class)
                .filter(pass -> pass.examination() != null)
                .map(pass -> String.join(
                        ":",
                        Integer.toString(pass.pass()),
                        Long.toString(pass.examination().inventoryCount()),
                        pass.examination().inventoryDigest(),
                        Long.toString(pass.examination().unfinishedAfter()),
                        Long.toString(pass.examination().examined())))
                .sorted()
                .toList();
        if (!inventories.isEmpty()) {
            line(text, "pass-inventories", inventories.size() + ":" + digestOfLines(inventories.stream()));
        }
        List<String> operations = items(EvidenceItem.ReassertionOperation.class)
                .map(operation -> String.join(
                        ":",
                        Integer.toString(operation.pass()),
                        operation.operation(),
                        operation.scope(),
                        operation.type(),
                        operation.stepBefore(),
                        operation.stepAfter(),
                        operation.operationClass().name(),
                        operation.receiptsDigest()))
                .sorted()
                .toList();
        if (!operations.isEmpty()) {
            line(text, "operations", operations.size() + ":" + digestOfLines(operations.stream()));
        }
        // Only when an authorization of a lift exists, so that the document of every other incident is byte for byte
        // as before.
        if (!lifts.isEmpty()) {
            List<String> lines = lifts.stream().map(Lift::line).sorted().toList();
            line(text, "lifts", lines.size() + ":" + digestOfLines(lines.stream()));
        }
        line(
                text,
                "items",
                digestOfLines(entries.stream()
                        .map(entry -> entry.item().kind() + ":" + entry.item().key() + ":" + entry.digest())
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
