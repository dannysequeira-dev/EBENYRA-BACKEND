package com.ebenyra.recoverycontrol.domain;

import com.ebenyra.common.domain.exceptions.Problem;
import java.time.Instant;
import java.util.EnumSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;

/**
 * The incident of the current recovery epoch and where its recovery stands. Every step has a guard,
 * and there is no step around one. An interrupted recovery resumes at the step it had reached.
 */
public record RecoveryIncident(
        UUID id,
        RecoveryEpoch epoch,
        RecoveryPhase phase,
        String reason,
        String initiatedBy,
        Instant initiatedAt,
        Optional<RestoreDeclaration> declaration,
        Optional<EvidenceFreeze> freeze) {

    private static final Pattern REASON = Pattern.compile("[ -~]{1,500}");

    /**
     * The only way an epoch advances. It may happen from any phase, because fencing is the safe
     * direction: a new incident replaces an unfinished one.
     */
    public static RecoveryIncident initiate(ControlHead head, UUID id, String reason, String actor, Instant now) {
        if (reason == null || reason.isBlank() || !REASON.matcher(reason).matches()) {
            throw Problem.invalid("INVALID_REQUEST", "A reason is 1 to 500 printable ASCII characters");
        }
        return new RecoveryIncident(
                id, head.epoch().next(), RecoveryPhase.FENCING, reason, actor, now, Optional.empty(), Optional.empty());
    }

    /** The first recovery epoch cuts over from the time before, so it restores nothing. */
    public boolean isGenesis() {
        return epoch.equals(RecoveryEpoch.ZERO.next());
    }

    /**
     * The fenced incident, once nothing can still act under an earlier lease: the quiet period has
     * passed and every service that asked for a lease since the start has reported a fenced gate.
     *
     * @param leasedSinceStart the services that asked for a lease since the incident started
     * @param fencedGates the services that reported a fenced gate of this epoch
     */
    public Optional<RecoveryIncident> fenced(
            Instant now, FenceTiming timing, Set<Participant> leasedSinceStart, Set<Participant> fencedGates) {
        boolean quiet = !now.isBefore(initiatedAt.plus(timing.quietPeriod()));
        if (phase != RecoveryPhase.FENCING || !quiet || !fencedGates.containsAll(leasedSinceStart)) {
            return Optional.empty();
        }
        return Optional.of(moved(RecoveryPhase.FENCED, declaration, freeze));
    }

    /**
     * Records what is restored before anything is. Only a checkpoint that was verified and registered
     * for this environment can be named, and the newest number never goes back because of it.
     *
     * @param named the registered checkpoint with the requested number, if there is one
     */
    public RecoveryIncident declareRestore(
            CheckpointSequence requested,
            Set<Participant> restored,
            Optional<BackupCheckpoint> named,
            ControlHead head) {
        return declareRestore(requested, restored, List.of(), named, head);
    }

    /**
     * @param scopes the scope list that the operator declares, sorted and without duplicates as
     *     {@link RestoreDeclaration#scopesOf} returns it; empty when none is declared
     */
    public RecoveryIncident declareRestore(
            CheckpointSequence requested,
            Set<Participant> restored,
            List<String> scopes,
            Optional<BackupCheckpoint> named,
            ControlHead head) {
        return declareRestore(requested, restored, scopes, named, Optional.empty(), head);
    }

    /**
     * @param scoped the newest registered checkpoint whose manifest states scopes, if any: the floor of the scopes that
     *     must be covered when the declared checkpoint states none, and an addition to those that it states
     */
    public RecoveryIncident declareRestore(
            CheckpointSequence requested,
            Set<Participant> restored,
            List<String> scopes,
            Optional<BackupCheckpoint> named,
            Optional<BackupCheckpoint> scoped,
            ControlHead head) {
        require(RecoveryPhase.FENCED, "A restore is declared while the services are fenced");
        if (requested.equals(CheckpointSequence.NONE)) {
            if (!restored.isEmpty()) {
                throw invalidDeclaration("A restored database comes from a registered checkpoint");
            }
            if (!scopes.isEmpty()) {
                throw invalidDeclaration("A scope list is declared together with a restore");
            }
            // Nothing is restored, so no manifest names the set. The floor is what the newest manifest that states
            // scopes held: those scopes still need a run, and the empty ones pass.
            RestoreDeclaration none = RestoreDeclaration.nothing();
            List<String> floor = scopesOf(scoped);
            return moved(
                    RecoveryPhase.RESTORING,
                    Optional.of(
                            scoped.isPresent()
                                    ? new RestoreDeclaration(
                                            none.checkpoint(),
                                            none.checkpointDigest(),
                                            none.restored(),
                                            List.of(),
                                            RestoreDeclaration.ScopeBasis.FLOOR,
                                            floor)
                                    : none),
                    freeze);
        }
        if (isGenesis()) {
            throw invalidDeclaration("The first recovery epoch restores nothing");
        }
        if (restored.isEmpty()) {
            throw invalidDeclaration("A checkpoint is named together with the databases it restores");
        }
        BackupCheckpoint checkpoint = named.filter(found -> found.sequence().equals(Optional.of(requested))
                        && requested.value() <= head.latestCheckpoint().value())
                .orElseThrow(() -> Problem.conflict("CHECKPOINT_UNKNOWN", "No such registered checkpoint"));
        BackupManifest manifest = checkpoint.manifest();
        if (!new ControlIdentity(manifest.environment(), manifest.deployment()).equals(head.identity())
                || !restored.stream()
                        .allMatch(participant -> manifest.dumpOrder().contains(participant.code()))) {
            throw Problem.conflict("CHECKPOINT_OUT_OF_SCOPE", "The checkpoint does not cover this restore");
        }
        List<String> own = manifest.expected().map(ExpectedScopes::scopes).orElse(null);
        List<String> floor = scopesOf(scoped);
        RestoreDeclaration.ScopeBasis basis = own != null
                ? RestoreDeclaration.ScopeBasis.MANIFEST
                : scoped.isPresent() ? RestoreDeclaration.ScopeBasis.FLOOR : RestoreDeclaration.ScopeBasis.NONE;
        java.util.TreeSet<String> expected = new java.util.TreeSet<>(floor);
        if (own != null) {
            expected.addAll(own);
        }
        return moved(
                RecoveryPhase.RESTORING,
                Optional.of(new RestoreDeclaration(
                        requested, checkpoint.digest(), restored, scopes, basis, List.copyOf(expected))),
                freeze);
    }

    private static List<String> scopesOf(Optional<BackupCheckpoint> scoped) {
        return scoped.flatMap(found -> found.manifest().expected())
                .map(ExpectedScopes::scopes)
                .orElse(List.of());
    }

    /** Every service restarted on its restored database and is ready to be sent its commands again. */
    public RecoveryIncident startReassertion(Set<Participant> reassertingGates) {
        require(RecoveryPhase.RESTORING, "Reassertion follows a declared restore");
        if (!reassertingGates.containsAll(EnumSet.allOf(Participant.class))) {
            throw blocked("Every service must report a gate that is ready for reassertion");
        }
        return moved(RecoveryPhase.REASSERTING, declaration, freeze);
    }

    public RecoveryIncident startReconciliation(EvidenceSet evidence) {
        require(RecoveryPhase.REASSERTING, "Reconciliation follows reassertion");
        evidence.requireReassertionFinished(declaration.orElse(null));
        return moved(RecoveryPhase.RECONCILING, declaration, freeze);
    }

    /**
     * Freezes the evidence for the two authorities. Only complete evidence without anything
     * unresolved can be frozen, so no approval can stand in for what is missing.
     */
    public RecoveryIncident freeze(EvidenceSet evidence, LogPosition controlHead) {
        require(RecoveryPhase.RECONCILING, "Evidence is frozen after reconciliation");
        RestoreDeclaration declared = declared();
        evidence.requireEligible(declared, epoch);
        String digest = evidence.digest(id, epoch, declared, controlHead.text());
        return moved(
                RecoveryPhase.AWAITING_AUTHORIZATION,
                declaration,
                Optional.of(new EvidenceFreeze(digest, controlHead.text())));
    }

    /** New evidence changes what an approval would cover. */
    public RecoveryIncident unfreeze() {
        require(RecoveryPhase.AWAITING_AUTHORIZATION, "Only frozen evidence is unfrozen");
        return moved(RecoveryPhase.RECONCILING, declaration, Optional.empty());
    }

    /** An approval is taken in only while the incident waits for the two authorities. */
    public void requireAwaitingApproval() {
        require(RecoveryPhase.AWAITING_AUTHORIZATION, "Approvals are taken in only while authorization is awaited");
    }

    /**
     * The only way to {@code OPEN}. The evidence must still be complete, and the authorization must
     * cover exactly this incident and its frozen evidence: no approval stands in for either.
     */
    public RecoveryIncident reopen(ReopenAuthorization authorization) {
        require(RecoveryPhase.AWAITING_AUTHORIZATION, "Only an incident that awaits authorization reopens");
        if (!authorization.covers(this)) {
            throw blocked("The authorization covers another incident or other evidence");
        }
        return moved(RecoveryPhase.OPEN, declaration, freeze);
    }

    /** Refuses unless the frozen evidence is still all there is, unchanged and complete. */
    public void requireEvidenceStillComplete(EvidenceSet evidence) {
        EvidenceFreeze frozen = freeze.filter(any -> phase == RecoveryPhase.AWAITING_AUTHORIZATION)
                .orElseThrow(() -> Problem.conflict("EVIDENCE_INCOMPLETE", "The evidence is not complete and frozen"));
        evidence.requireEligible(declared(), epoch);
        if (!frozen.digest().equals(evidence.digest(id, epoch, declared(), frozen.controlHead()))) {
            throw Problem.conflict("EVIDENCE_INCOMPLETE", "The evidence differs from what was frozen");
        }
    }

    /** Which evidence belongs to the phase, and that it belongs to this incident and restore. */
    public void requireAccepts(SubmittedEvidence submitted) {
        if (!submitted.incident().equals(id) || !submitted.epoch().equals(epoch)) {
            throw EvidenceItem.invalid("The evidence is bound to another incident or epoch");
        }
        EvidenceItem item = submitted.item();
        if (!item.acceptedIn(phase)) {
            throw blocked("This evidence is not accepted in the phase " + phase);
        }
        if (item instanceof EvidenceItem.Run run
                && !run.checkpoint().equals(declared().checkpoint())) {
            throw EvidenceItem.invalid("The run checked another checkpoint than the declared one");
        }
        if (item instanceof EvidenceItem.Run run) {
            requireScopeDeclared(run.scope());
        }
    }

    /** When the restore requires scopes, a run is accepted only for one of them. */
    public void requireScopeDeclared(String scope) {
        if (declared().restrictsScopes() && !declared().requiredScopes().contains(scope)) {
            throw EvidenceSet.scopeUnexpected(scope);
        }
    }

    /** A run ticket is issued while runs are accepted, which is while the incident reconciles or awaits. */
    public void requireAcceptsRunTicket() {
        if (phase != RecoveryPhase.RECONCILING && phase != RecoveryPhase.AWAITING_AUTHORIZATION) {
            throw blocked("A run ticket is issued only while the incident reconciles or awaits authorization");
        }
    }

    public RestoreDeclaration declared() {
        return declaration.orElseThrow(() -> blocked("No restore is declared"));
    }

    private void require(RecoveryPhase expected, String why) {
        if (phase != expected) {
            throw blocked(why);
        }
    }

    private RecoveryIncident moved(
            RecoveryPhase next, Optional<RestoreDeclaration> nextDeclaration, Optional<EvidenceFreeze> nextFreeze) {
        return new RecoveryIncident(id, epoch, next, reason, initiatedBy, initiatedAt, nextDeclaration, nextFreeze);
    }

    private static Problem blocked(String why) {
        return Problem.conflict("RECOVERY_PHASE_BLOCKED", why);
    }

    private static Problem invalidDeclaration(String why) {
        return Problem.invalid("INVALID_DECLARATION", why);
    }
}
