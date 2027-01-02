package com.ebenyra.identity.application;

import com.ebenyra.common.application.ports.UnitOfWork;
import com.ebenyra.common.domain.exceptions.ErrorKind;
import com.ebenyra.common.domain.exceptions.Problem;
import com.ebenyra.identity.application.port.AuthorityKeys;
import com.ebenyra.identity.application.port.Governance;
import com.ebenyra.identity.application.port.Invitations;
import com.ebenyra.identity.application.port.Journal;
import com.ebenyra.identity.application.port.SubjectSecuritySource;
import com.ebenyra.identity.application.port.Subjects;
import com.ebenyra.identity.domain.Statement;
import com.ebenyra.identity.domain.SubjectState;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * The import of a new epoch (C3 clarification 15, ADR-032). It reads every witness, S01 and S03, and applies nothing
 * before all of them answered. What they read before the restore only ever restricts: a
 * lock, a disabling or a change of credentials that the backup does not hold locks or disables the subject again, marks
 * are set again and the newest recovery key of each tenant is kept, so that an older one signs nothing. A lost enabling
 * leaves the grants waiting for their tenant, as the enabling did. Nothing is unlocked, unmarked or granted by it.
 *
 * <p>The import stays pending when a witness witnessed nothing, holds that the history differs, or has a copy that ends
 * before the backup does. Only a statement of both offline authority keys imports what they hold nevertheless.
 */
public class Restoration {

    private static final Logger LOG = LoggerFactory.getLogger(Restoration.class);
    private static final Call SYSTEM = new Call("identity", null, null);
    private static final List<String> STATES =
            List.of("SubjectLocked", "SubjectUnlocked", "SubjectDisabled", "SubjectEnabled");
    private static final Set<String> LIFTING = Set.of("SubjectUnlocked", "SubjectEnabled");
    private static final Set<String> RENEWING = Set.of("CredentialChanged", "SubjectUnlocked");
    private static final String OVERRIDE = "IMPORT_OVERRIDE";
    private static final Duration LONGEST = Duration.ofHours(24);

    private final UnitOfWork transaction;
    private final EpochGate epochs;
    private final Journal journal;
    private final Subjects subjects;
    private final Governance governance;
    private final Records records;
    private final List<SubjectSecuritySource> sources;
    private final AuthorityKeys authorityKeys;
    private final Invitations invitations;
    private final Bootstrap.Settings settings;
    private final Clock clock;
    private String waitingFor;

    public Restoration(
            UnitOfWork transaction,
            EpochGate epochs,
            Journal journal,
            Subjects subjects,
            Governance governance,
            Records records,
            List<SubjectSecuritySource> sources,
            AuthorityKeys authorityKeys,
            Invitations invitations,
            Bootstrap.Settings settings,
            Clock clock) {
        this.transaction = transaction;
        this.epochs = epochs;
        this.journal = journal;
        this.subjects = subjects;
        this.governance = governance;
        this.records = records;
        this.sources = List.copyOf(sources);
        this.authorityKeys = authorityKeys;
        this.invitations = invitations;
        this.settings = settings;
        this.clock = clock;
    }

    /** Does nothing unless an import is pending. A failure or a copy that falls short leaves it pending. */
    public void importPending() {
        Journal.Epochs seen = epochs.openForImport();
        if (seen.imported() >= seen.security()) {
            return;
        }
        List<List<SubjectSecuritySource.Page>> read = read();
        String shortfall = shortfall(read, seen);
        if (shortfall != null) {
            if (!shortfall.equals(waitingFor)) {
                LOG.error("The import of security epoch {} waits: {}", seen.security(), shortfall);
                waitingFor = shortfall;
            }
            return;
        }
        transaction.run(() -> {
            Journal.Epochs held = journal.lockEpochsForOpening();
            if (held.security() == seen.security() && held.imported() < held.security()) {
                apply(read, held, "SYSTEM", null, "epoch.import", "");
            }
        });
    }

    /**
     * Imports what S01 holds although it falls short: explicit, by two people who hold one offline key each, used once
     * and recorded.
     */
    public void override(Call call, String text, String firstSignature, String secondSignature) {
        Journal.Epochs seen = epochs.openForImport();
        if (seen.imported() >= seen.security()) {
            throw Problem.conflict("IMPORT_NOT_PENDING", "No import is pending");
        }
        Statement statement = authorityKeys.signed(String.valueOf(text), firstSignature, secondSignature)
                ? Statement.parse(text)
                        .filter(found -> stands(found, seen.security()))
                        .orElse(null)
                : null;
        if (statement == null) {
            throw refused();
        }
        List<List<SubjectSecuritySource.Page>> read = read();
        String shortfall = shortfall(read, seen);
        transaction.run(() -> {
            Journal.Epochs held = journal.lockEpochsForOpening();
            if (held.security() != seen.security()
                    || held.imported() >= held.security()
                    || !invitations.useStatement(statement.id(), OVERRIDE, held.security(), clock.instant())) {
                throw refused();
            }
            apply(
                    read,
                    held,
                    "AUTHORITY_KEYS",
                    statement.id().toString(),
                    "epoch.import.override",
                    " shortfall=" + (shortfall == null ? "NONE" : shortfall) + " presenter=" + call.presenter());
        });
        LOG.warn("Security epoch {} was imported by a statement of the authority keys", seen.security());
    }

    private static Problem refused() {
        return new Problem(ErrorKind.FORBIDDEN, "STATEMENT_REFUSED", "The statement was refused", false);
    }

    private boolean stands(Statement statement, long epoch) {
        Instant now = clock.instant();
        return OVERRIDE.equals(statement.purpose())
                && !settings.environment().isBlank()
                && settings.environment().equals(statement.environment())
                && settings.deployment().equals(statement.deployment())
                && statement.epoch() == epoch
                && statement.emails().isEmpty()
                && statement.locks().isEmpty()
                && statement.expires().isAfter(now)
                && !statement.expires().isAfter(now.plus(LONGEST));
    }

    private static String shortfall(List<List<SubjectSecuritySource.Page>> read, Journal.Epochs held) {
        return read.stream()
                .map(pages -> shortfall(pages.getFirst().witness(), held))
                .filter(Objects::nonNull)
                .findFirst()
                .orElse(null);
    }

    /** Why what a witness holds is not enough for this backup, or null when it is. */
    private static String shortfall(SubjectSecuritySource.Witness witness, Journal.Epochs held) {
        if (witness == null || witness.number() == 0 || witness.copiedAt() == null) {
            return "NOTHING_WITNESSED";
        }
        if (witness.alarm()) {
            return "ALARM";
        }
        boolean behind = witness.factsEpoch() < held.imported() || witness.factsPosition() < held.restoredPosition();
        return behind ? "COPY_BEHIND_BACKUP" : null;
    }

    private List<List<SubjectSecuritySource.Page>> read() {
        return sources.stream().map(Restoration::read).toList();
    }

    private static List<SubjectSecuritySource.Page> read(SubjectSecuritySource source) {
        List<SubjectSecuritySource.Page> pages = new ArrayList<>();
        UUID after = null;
        do {
            SubjectSecuritySource.Page page = source.read(after);
            pages.add(page);
            after = page.next();
        } while (after != null);
        return pages;
    }

    private void apply(
            List<List<SubjectSecuritySource.Page>> read,
            Journal.Epochs held,
            String actorKind,
            String actorId,
            String operation,
            String note) {
        long epoch = held.security();
        var now = clock.instant();
        List<SubjectSecuritySource.Page> pages =
                read.stream().flatMap(List::stream).toList();
        for (SubjectSecuritySource.Page page : pages) {
            page.marks().forEach(tenant -> {
                governance.lockTenant(tenant);
                governance.mark(tenant, now);
            });
            page.keys().forEach(key -> {
                governance.lockTenant(key.tenantId());
                governance.witnessKey(key.tenantId(), key.version(), key.fingerprint());
            });
        }
        Map<UUID, List<SubjectSecuritySource.Fact>> bySubject = pages.stream()
                .flatMap(page -> page.facts().stream())
                .collect(Collectors.groupingBy(SubjectSecuritySource.Fact::subjectId));
        // The tenant heads before any subject, as every command of authority takes them.
        bySubject.entrySet().stream()
                .filter(entry -> lostEnabling(entry.getValue(), held))
                .flatMap(entry -> governance.tenantsOf(entry.getKey()).stream())
                .distinct()
                .sorted()
                .forEach(governance::lockTenant);
        int restricted = 0;
        for (var entry : bySubject.entrySet()) {
            if (restrict(entry.getKey(), entry.getValue(), held)) {
                restricted++;
            }
        }
        journal.audit(new Journal.Audit(
                actorKind,
                actorId,
                "identity",
                null,
                null,
                operation,
                true,
                "subjects=" + restricted + note,
                epoch,
                null,
                null,
                now));
        journal.imported(epoch);
        LOG.warn("Security epoch {} imported; {} subjects are restricted again", epoch, restricted);
    }

    private boolean restrict(UUID id, List<SubjectSecuritySource.Fact> facts, Journal.Epochs held) {
        var state = latestState(facts);
        boolean lostRestriction = state.filter(fact -> lost(fact, held) && !LIFTING.contains(fact.type()))
                .isPresent();
        if (lostEnabling(facts, held)) {
            var known = subjects.lock(id).isPresent();
            if (known) {
                governance.unconfirm(id);
                governance.tenantsOf(id).forEach(governance::raiseVersion);
                governance.raiseVersion(null);
            }
        }
        // A lost unlock counts like a lost change of credentials: nothing usable from before it stays (C4).
        boolean lostCredential = facts.stream().anyMatch(fact -> RENEWING.contains(fact.type()) && lost(fact, held));
        if (!lostRestriction && !lostCredential) {
            return false;
        }
        var subject = subjects.lock(id).orElse(null);
        boolean disabled =
                state.filter(fact -> "SubjectDisabled".equals(fact.type())).isPresent();
        SubjectState target = disabled ? SubjectState.DISABLED : SubjectState.LOCKED;
        if (subject == null
                || subject.state() == SubjectState.PENDING
                || subject.state() == SubjectState.EXPIRED
                || subject.state() == SubjectState.DISABLED
                || subject.state() == target) {
            return false;
        }
        long version = subjects.change(id, target);
        records.factBy(
                "SYSTEM",
                "identity",
                SYSTEM,
                held.security(),
                disabled ? "SubjectDisabled" : "SubjectLocked",
                id,
                version,
                Map.of("reason", "RESTORE_IMPORT"));
        return true;
    }

    private static Optional<SubjectSecuritySource.Fact> latestState(List<SubjectSecuritySource.Fact> facts) {
        return facts.stream()
                .filter(fact -> STATES.contains(fact.type()))
                .max(Comparator.comparingLong(SubjectSecuritySource.Fact::epoch)
                        .thenComparingLong(SubjectSecuritySource.Fact::position));
    }

    private static boolean lostEnabling(List<SubjectSecuritySource.Fact> facts, Journal.Epochs held) {
        return latestState(facts)
                .filter(fact -> "SubjectEnabled".equals(fact.type()) && lost(fact, held))
                .isPresent();
    }

    /** A fact of before this epoch that the restored store does not hold. */
    private static boolean lost(SubjectSecuritySource.Fact fact, Journal.Epochs held) {
        return fact.epoch() < held.security() && fact.position() > held.restoredPosition();
    }
}
