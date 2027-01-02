package com.ebenyra.tenancypolicy.application;

import com.ebenyra.common.domain.exceptions.Problem;
import com.ebenyra.tenancypolicy.application.port.Organization;
import com.ebenyra.tenancypolicy.application.port.Policies;
import com.ebenyra.tenancypolicy.application.port.Records;
import com.ebenyra.tenancypolicy.application.port.TransactionContext;
import com.ebenyra.tenancypolicy.domain.BundleRef;
import com.ebenyra.tenancypolicy.domain.Canonical;
import com.ebenyra.tenancypolicy.domain.ChangeAction;
import com.ebenyra.tenancypolicy.domain.ChangeRequest;
import com.ebenyra.tenancypolicy.domain.EffectivePolicy;
import com.ebenyra.tenancypolicy.domain.Level;
import com.ebenyra.tenancypolicy.domain.PolicyKey;
import com.ebenyra.tenancypolicy.domain.PolicyResolution;
import com.ebenyra.tenancypolicy.domain.Principal;
import com.ebenyra.tenancypolicy.domain.Statement;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;

/** Policy versions, their publication history (F012-04) and the effective policy of a book. */
public class PolicyService {

    /** Publication and withdrawal act at least this long before they take effect. */
    public static final Duration LEAD = Duration.ofSeconds(15);

    /** A past instant younger than the longest transaction may still change: it is not answered. */
    public static final Duration SETTLING = Duration.ofSeconds(5);

    /** The most book records that one publication rewrites. */
    public static final int MAX_BOOKS = 500;

    private static final String BUNDLE = "POLICY_BUNDLE";

    private final Commands commands;
    private final Organization organization;
    private final Records records;
    private final Policies policies;
    private final PolicyReader reader;
    private final TransactionContext context;
    private final DirectoryWriter directory;
    private final ChangeLedger changes;
    private final Facts facts;

    public PolicyService(
            Commands commands,
            Organization organization,
            Records records,
            Policies policies,
            PolicyReader reader,
            TransactionContext context,
            DirectoryWriter directory,
            ChangeLedger changes,
            Facts facts) {
        this.commands = commands;
        this.organization = organization;
        this.records = records;
        this.policies = policies;
        this.reader = reader;
        this.context = context;
        this.directory = directory;
        this.changes = changes;
        this.facts = facts;
    }

    /** A new draft of a bundle. Its content never changes. */
    public Answer createVersion(Command command, String bundleKey, UUID tenantId, Map<String, String> values) {
        BundleRef bundle = BundleRef.parse(bundleKey);
        authorizeWrite(command.actor(), bundle, tenantId);
        Map<String, String> canonical = canonical(bundle.level(), values);
        String digest = Canonical.digest(canonical);
        return commands.run(command, tenantId, List.of("policy.version", bundle.key(), digest), () -> {
            policies.lockBundle(bundle, owner(command.actor(), bundle, tenantId), true);
            int number = policies.nextNumber(bundle.key());
            policies.add(
                    bundle.key(),
                    tenantId,
                    number,
                    canonical,
                    digest,
                    command.actor().name(),
                    command.reason());
            return Answer.done("bundle", bundle.key(), "number", number, "state", "DRAFT", "digest", digest);
        });
    }

    /** Submits a version for publication from a stated instant. A second person approves. */
    public Answer submit(Command command, String bundleKey, UUID tenantId, int number, Instant effectiveFrom) {
        BundleRef bundle = BundleRef.parse(bundleKey);
        authorizeWrite(command.actor(), bundle, tenantId);
        if (effectiveFrom == null) {
            throw Problem.invalid("INVALID_REQUEST", "effectiveFrom is required");
        }
        Instant from = effectiveFrom.truncatedTo(ChronoUnit.MICROS);
        List<Object> fields = List.of("policy.submission", bundle.key(), number, from);
        return commands.run(command, tenantId, fields, () -> {
            policies.lockBundle(bundle, owner(command.actor(), bundle, tenantId), true);
            Policies.Version version = policies.version(bundle.key(), number).orElseThrow(Problem::notFound);
            requireLead(from);
            refuseWidening(bundle, tenantId, version.values(), from);
            if ("DRAFT".equals(version.state())) {
                policies.submit(bundle.key(), number);
            }
            return changes.open(
                    command,
                    ChangeAction.POLICY_PUBLICATION,
                    tenantId,
                    bookOf(bundle, tenantId),
                    "bundle",
                    bundle.key(),
                    "number",
                    number,
                    "versionDigest",
                    version.digest(),
                    "effectiveFrom",
                    from);
        });
    }

    /** The book that a change of this bundle needs: its own, or that of its brand. */
    private UUID bookOf(BundleRef bundle, UUID tenantId) {
        return switch (bundle.level()) {
            case BOOK -> UUID.fromString(bundle.reference());
            case BRAND ->
                organization
                        .brand(tenantId, UUID.fromString(bundle.reference()))
                        .orElseThrow(Problem::notFound)
                        .bookId();
            default -> null;
        };
    }

    /** Only a publication that is not yet effective can be withdrawn. */
    public Answer withdraw(Command command, String bundleKey, UUID tenantId, int number) {
        BundleRef bundle = BundleRef.parse(bundleKey);
        authorizeWrite(command.actor(), bundle, tenantId);
        return commands.run(command, tenantId, List.of("policy.withdrawal", bundle.key(), number), () -> {
            policies.lockBundle(bundle, owner(command.actor(), bundle, tenantId), true);
            policies.version(bundle.key(), number).orElseThrow(Problem::notFound);
            Instant notBefore = context.now().plus(LEAD);
            Instant from = policies.liveStart(bundle.key(), number, notBefore)
                    .orElseThrow(() -> Problem.conflict(
                            "EFFECTIVE_TIME_IN_PAST", "No publication of the version can still be withdrawn"));
            int sequence = policies.withdraw(
                    bundle.key(), tenantId, number, from, command.actor().name(), command.reason());
            rewrite(bundle, tenantId, false);
            facts.record(
                    command,
                    "PolicyPublicationWithdrawn",
                    BUNDLE,
                    bundle.id(),
                    sequence,
                    tenantId,
                    "bundle",
                    bundle.key(),
                    "number",
                    number,
                    "effectiveFrom",
                    from);
            return Answer.done("bundle", bundle.key(), "number", number, "withdrawnFrom", from);
        });
    }

    Answer applyPublication(Command command, ChangeRequest change) {
        BundleRef bundle = BundleRef.parse(change.content().get("bundle"));
        int number = Integer.parseInt(change.content().get("number"));
        Instant from = Instant.parse(change.content().get("effectiveFrom"));
        UUID tenantId = change.tenantId();
        policies.lockBundle(bundle, policies.owner(bundle.key()).orElseThrow(Problem::notFound), true);
        Policies.Version version = policies.version(bundle.key(), number).orElseThrow(Problem::notFound);
        if (!version.digest().equals(change.content().get("versionDigest"))) {
            throw Problem.conflict("CONTENT_CHANGED", "The version is not the one that was submitted");
        }
        if (version.author().equals(command.actor().name())) {
            throw Problem.conflict("SAME_PRINCIPAL", "Nobody approves a version that they wrote");
        }
        // Read after the bundle lock.
        requireLead(from);
        if (policies.liveAt(bundle.key(), from)) {
            throw Problem.conflict("EFFECTIVE_TIME_TAKEN", "The bundle has a publication at this instant");
        }
        int sequence = policies.publish(
                bundle.key(),
                tenantId,
                number,
                from,
                change.requester(),
                command.actor().name(),
                command.reason());
        rewrite(bundle, tenantId, true);
        facts.record(
                command,
                "PolicyVersionPublished",
                BUNDLE,
                bundle.id(),
                sequence,
                tenantId,
                "bundle",
                bundle.key(),
                "level",
                bundle.level(),
                "number",
                number,
                "effectiveFrom",
                from);
        return Answer.done("bundle", bundle.key(), "number", number, "effectiveFrom", from);
    }

    /** The policy that governs a book, or a brand of it, at an instant. */
    public EffectivePolicy effective(Principal actor, UUID tenantId, UUID bookId, UUID brandId, Instant at) {
        actor.require("tenancy:policy.read");
        actor.requireBook(tenantId, bookId);
        return commands.read(tenantId, () -> {
            organization.book(tenantId, bookId).orElseThrow(Problem::notFound);
            if (brandId != null) {
                organization
                        .brand(tenantId, brandId)
                        .filter(brand -> brand.bookId().equals(bookId))
                        .orElseThrow(Problem::notFound);
            }
            Instant now = context.now();
            if (at != null && !at.isAfter(now) && at.isAfter(now.minus(SETTLING))) {
                throw Problem.conflict(
                        "INSTANT_NOT_SETTLED", "A change of this instant may still be committing; ask again");
            }
            return reader.effective(tenantId, bookId, brandId, at == null ? now : at);
        });
    }

    private void requireLead(Instant from) {
        if (from.isBefore(context.now().plus(LEAD))) {
            throw Problem.conflict("EFFECTIVE_TIME_IN_PAST", "A publication takes effect at least 15 seconds from now");
        }
    }

    /** Directory records of the books that the bundle governs, after the lock of the directory head. */
    private void rewrite(BundleRef bundle, UUID tenantId, boolean bounded) {
        // The head first: a book that is created, assigned or bound meanwhile is either selected here or written
        // after this publication, and then with it.
        directory.lock();
        List<Records.Owned> books = switch (bundle.level()) {
            case PLATFORM -> records.books();
            case JURISDICTION -> records.booksOfJurisdiction(bundle.reference());
            case TENANT -> records.booksOfTenant(tenantId);
            case OPERATOR -> records.booksOfOperator(UUID.fromString(bundle.reference()));
            case BOOK -> List.of(new Records.Owned(tenantId, UUID.fromString(bundle.reference())));
            case BRAND -> List.of();
        };
        if (bounded && books.size() > MAX_BOOKS) {
            throw Problem.conflict("TOO_MANY_BOOKS", "One publication rewrites at most 500 book records");
        }
        directory.books(books, false);
    }

    private void refuseWidening(BundleRef bundle, UUID tenantId, Map<String, String> values, Instant at) {
        List<BundleRef> above = new ArrayList<>();
        above.add(BundleRef.platform());
        switch (bundle.level()) {
            case OPERATOR -> above.add(BundleRef.of(Level.TENANT, tenantId));
            case BOOK -> above.addAll(reader.bundles(tenantId, UUID.fromString(bundle.reference()), null, at));
            case BRAND -> {
                UUID bookId = organization
                        .brand(tenantId, UUID.fromString(bundle.reference()))
                        .orElseThrow(Problem::notFound)
                        .bookId();
                above.addAll(reader.bundles(tenantId, bookId, null, at));
            }
            default -> {}
        }
        List<String> keys = above.stream()
                .filter(higher -> higher.level().compareTo(bundle.level()) < 0)
                .map(BundleRef::key)
                .distinct()
                .toList();
        List<Statement> statements = policies.statements(keys, at);
        values.forEach((name, value) -> {
            PolicyKey key = PolicyKey.of(name);
            List<String> higher = statements.stream()
                    .filter(statement -> statement.key() == key)
                    .map(Statement::value)
                    .toList();
            if (PolicyResolution.widens(key, value, higher)) {
                throw Problem.conflict("POLICY_WIDENS_PROTECTION", "A higher level is stricter about " + key.key());
            }
        });
    }

    private static Map<String, String> canonical(Level level, Map<String, String> values) {
        if (values == null || values.isEmpty() || values.size() > PolicyKey.values().length) {
            throw Problem.invalid("INVALID_REQUEST", "values must state at least one registered key");
        }
        Map<String, String> canonical = new TreeMap<>();
        values.forEach((name, value) -> {
            PolicyKey key = PolicyKey.of(name);
            if (!key.levels().contains(level)) {
                throw Problem.invalid("KEY_NOT_ALLOWED_AT_LEVEL", "The key is not stated at this level");
            }
            canonical.put(key.key(), key.canonical(value));
        });
        return canonical;
    }

    private static void authorizeWrite(Principal actor, BundleRef bundle, UUID tenantId) {
        actor.require("tenancy:policy.write");
        if (bundle.global()) {
            actor.requirePlatform();
            if (tenantId != null) {
                throw Problem.invalid("INVALID_REQUEST", "A platform or jurisdiction policy has no tenant");
            }
            return;
        }
        if (tenantId == null) {
            throw Problem.invalid("INVALID_REQUEST", "tenantId is required");
        }
        // The exact kind of the level: tenant and operator bundles take a tenant, book and brand bundles a book.
        switch (bundle.level()) {
            case BOOK -> actor.requireBook(tenantId, UUID.fromString(bundle.reference()));
            case BRAND -> actor.requireBook(tenantId, actor.bookId());
            default -> actor.requireTenant(tenantId);
        }
        if (bundle.level() == Level.TENANT && !bundle.reference().equals(tenantId.toString())) {
            throw Problem.notFound();
        }
    }

    /** What the bundle belongs to, checked to be of the tenant. */
    private Policies.Owner owner(Principal actor, BundleRef bundle, UUID tenantId) {
        UUID id = bundle.global() ? null : UUID.fromString(bundle.reference());
        return switch (bundle.level()) {
            case PLATFORM, JURISDICTION -> new Policies.Owner(null, null, null, null);
            case TENANT -> {
                organization.tenant(tenantId).orElseThrow(Problem::notFound);
                yield new Policies.Owner(tenantId, null, null, null);
            }
            case OPERATOR -> {
                organization.operator(tenantId, id).orElseThrow(Problem::notFound);
                yield new Policies.Owner(tenantId, id, null, null);
            }
            case BOOK -> {
                organization.book(tenantId, id).orElseThrow(Problem::notFound);
                yield new Policies.Owner(tenantId, null, id, null);
            }
            case BRAND -> {
                actor.requireBook(
                        tenantId,
                        organization
                                .brand(tenantId, id)
                                .orElseThrow(Problem::notFound)
                                .bookId());
                yield new Policies.Owner(tenantId, null, null, id);
            }
        };
    }
}
