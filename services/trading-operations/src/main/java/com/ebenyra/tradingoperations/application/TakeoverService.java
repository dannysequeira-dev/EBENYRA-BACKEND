package com.ebenyra.tradingoperations.application;

import com.ebenyra.common.application.ports.UnitOfWork;
import com.ebenyra.common.domain.exceptions.ErrorKind;
import com.ebenyra.common.domain.exceptions.Problem;
import com.ebenyra.common.domain.identity.RequestHash;
import com.ebenyra.common.domain.valueobjects.Scope;
import com.ebenyra.tradingoperations.application.port.FamilyStore;
import com.ebenyra.tradingoperations.application.port.FollowReads;
import com.ebenyra.tradingoperations.application.port.FollowStore;
import com.ebenyra.tradingoperations.application.port.PersonAuthority;
import com.ebenyra.tradingoperations.application.port.ResponsibilityStore;
import com.ebenyra.tradingoperations.domain.Attribution;
import com.ebenyra.tradingoperations.domain.FamilyConfig;
import com.ebenyra.tradingoperations.domain.FollowRule;
import com.ebenyra.tradingoperations.domain.Work;
import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * Lists the standing work of a book and lets the person who calls become responsible for it (contracts/delegated-context.md,
 * "Taking over rules and families"). The rule or family itself is not touched; only an entry is appended.
 */
public class TakeoverService {

    private static final int MOST_ITEMS = 100;

    public enum State {
        /** No person is responsible yet: the work of a workload. */
        UNATTENDED,
        HELD,
        NEEDS_CONFIRMATION
    }

    /**
     * @param sequence of the newest responsibility entry, 0 when there is none
     * @param rule the content of a rule, null for a family
     */
    public record Listed(
            Work.Kind kind,
            UUID profileId,
            UUID eventId,
            long version,
            String digest,
            long sequence,
            String author,
            String responsible,
            State state,
            String cause,
            Instant expiresAt,
            FollowRule rule,
            FamilyConfig family) {}

    public record Listing(List<Listed> data) {
        public Listing {
            data = List.copyOf(data);
        }
    }

    /** A family is named by template, period and conditions too. */
    public record Item(
            Work.Kind kind,
            UUID profileId,
            UUID eventId,
            UUID templateId,
            String periodCode,
            String conditions,
            Long version,
            String digest,
            Long expectedSequence) {}

    /**
     * @param refusal null when the item was taken over
     * @param withoutLiveOffer markets of a rule taken over that have no live offer now, or could not be asked about
     */
    public record Result(Item item, String refusal, List<UUID> withoutLiveOffer) {
        public Result {
            withoutLiveOffer = List.copyOf(withoutLiveOffer);
        }
    }

    public record Results(List<Result> data) {
        public Results {
            data = List.copyOf(data);
        }
    }

    private final FollowStore follows;
    private final FamilyStore families;
    private final ResponsibilityStore responsibilities;
    private final PersonAuthority authority;
    private final FollowReads reads;
    private final UnitOfWork transaction;
    private final Clock clock;

    public TakeoverService(
            FollowStore follows,
            FamilyStore families,
            ResponsibilityStore responsibilities,
            PersonAuthority authority,
            FollowReads reads,
            UnitOfWork transaction,
            Clock clock) {
        this.follows = follows;
        this.families = families;
        this.responsibilities = responsibilities;
        this.authority = authority;
        this.reads = reads;
        this.transaction = transaction;
        this.clock = clock;
    }

    /** A person who follows another book needs both permissions there too; a context states one book only. */
    public void requireSourceBook(Scope source, Attribution person) {
        var answer = authority.ask(source, person.subject());
        if (answer == PersonAuthority.Answer.DENIED) {
            throw Problem.forbidden();
        }
        if (answer == PersonAuthority.Answer.UNKNOWN) {
            throw new Problem(
                    ErrorKind.UNAVAILABLE,
                    "AUTHORITY_UNAVAILABLE",
                    "The authority in the followed book cannot be told now",
                    true);
        }
    }

    /** @param responsible only the work of this person; null for all. @param state null for all */
    public Listing standing(Scope scope, String responsible, State state) {
        return transaction.readOnly(() -> {
            List<Listed> listed = new ArrayList<>();
            for (FollowRule rule : follows.standing(scope, now())) {
                var work = Work.rule(rule.profileId(), rule.eventId(), rule.version());
                listed.add(listed(scope, work, rule.actor(), rule.expiresAt(), rule, null));
            }
            for (FamilyConfig family : families.standing(scope)) {
                if (family.enabled()) {
                    listed.add(listed(scope, Work.family(family), family.actor(), null, null, family));
                }
            }
            return new Listing(listed.stream()
                    .filter(one -> responsible == null || responsible.equals(one.responsible()))
                    .filter(one -> state == null || state == one.state())
                    .toList());
        });
    }

    public Results claim(Scope scope, Attribution person, String reason, List<Item> items) {
        if (reason == null || reason.isBlank() || reason.length() > 500 || reason.indexOf(0) >= 0) {
            throw Problem.invalid("REASON_REQUIRED", "A reason of at most 500 characters is required");
        }
        if (items == null || items.isEmpty() || items.size() > MOST_ITEMS) {
            throw Problem.invalid("INVALID_REQUEST", "Between 1 and 100 items are taken over at once");
        }
        List<Result> results = new ArrayList<>();
        for (Item item : items) {
            results.add(one(scope, person, reason, item));
        }
        return new Results(results);
    }

    /** One item, in its own transaction. */
    private Result one(Scope scope, Attribution person, String reason, Item item) {
        if (item == null
                || item.kind() == null
                || item.profileId() == null
                || item.eventId() == null
                || item.version() == null
                || item.digest() == null
                || item.expectedSequence() == null) {
            return new Result(item, "INVALID_REQUEST", List.of());
        }
        FollowRule rule = item.kind() == Work.Kind.RULE
                ? transaction
                        .readOnly(() -> follows.rule(scope, item.profileId(), item.eventId()))
                        .orElse(null)
                : null;
        var source = rule == null ? null : rule.source();
        if (source != null
                && source.kind() == FollowRule.Kind.BOOK
                && !source.bookId().equals(scope.bookId())) {
            try {
                requireSourceBook(new Scope(scope.tenantId(), source.bookId()), person);
            } catch (Problem refused) {
                return new Result(item, refused.code(), List.of());
            }
        }
        Optional<String> refusal = transaction.call(() -> judged(scope, person, reason, item));
        if (refusal.isPresent()) {
            return new Result(item, refusal.get(), List.of());
        }
        return new Result(item, null, rule == null ? List.of() : notOffered(scope, rule));
    }

    private Optional<String> judged(Scope scope, Attribution person, String reason, Item item) {
        Work work;
        String digest;
        if (item.kind() == Work.Kind.RULE) {
            follows.orderRuleChanges(scope.tenantId());
            var latest = follows.rule(scope, item.profileId(), item.eventId());
            if (latest.isEmpty()) {
                return Optional.of("NOT_FOUND");
            }
            if (latest.get().version() != item.version()) {
                return Optional.of("STALE_VERSION");
            }
            if (!latest.get().follows(now())) {
                return Optional.of("EXPIRED_OR_STOPPED");
            }
            work = Work.rule(item.profileId(), item.eventId(), item.version());
            digest = digest(latest.get());
        } else {
            if (item.templateId() == null || item.periodCode() == null || item.conditions() == null) {
                return Optional.of("INVALID_REQUEST");
            }
            var latest = families.latest(
                    scope, item.profileId(), item.eventId(), item.templateId(), item.periodCode(), item.conditions());
            if (latest.isEmpty()) {
                return Optional.of("NOT_FOUND");
            }
            if (latest.get().version() != item.version()) {
                return Optional.of("STALE_VERSION");
            }
            if (!latest.get().enabled()) {
                return Optional.of("EXPIRED_OR_STOPPED");
            }
            work = Work.family(latest.get());
            digest = digest(latest.get());
        }
        if (!digest.equals(item.digest())) {
            return Optional.of("CONTENT_CHANGED");
        }
        long sequence = responsibilities
                .latest(scope, work)
                .map(ResponsibilityStore.Entry::sequence)
                .orElse(0L);
        var entry = new ResponsibilityStore.Entry(
                sequence + 1, person.subject(), person.decisionId(), null, digest, reason, now());
        return sequence == item.expectedSequence() && responsibilities.claim(scope, work, entry)
                ? Optional.empty()
                : Optional.of("RESPONSIBILITY_CHANGED");
    }

    /** Taking over gives back authority, not prices: these come back only with new input or a price by hand. */
    private List<UUID> notOffered(Scope scope, FollowRule rule) {
        List<UUID> missing = new ArrayList<>();
        for (var market : rule.markets()) {
            boolean offered = false;
            try {
                offered = reads.offered(scope, rule.profileId(), market.marketId());
            } catch (Problem unknown) {
                // Reported as not offered: somebody has to look.
            }
            if (!offered) {
                missing.add(market.marketId());
            }
        }
        return missing;
    }

    private Listed listed(
            Scope scope, Work work, String author, Instant expiresAt, FollowRule rule, FamilyConfig family) {
        var entry = responsibilities.latest(scope, work);
        String responsible = entry.map(ResponsibilityStore.Entry::person).orElse(null);
        State state = entry.isEmpty() ? State.UNATTENDED : responsible == null ? State.NEEDS_CONFIRMATION : State.HELD;
        return new Listed(
                work.kind(),
                work.profileId(),
                work.eventId(),
                work.version(),
                rule == null ? digest(family) : digest(rule),
                entry.map(ResponsibilityStore.Entry::sequence).orElse(0L),
                author,
                responsible,
                state,
                entry.map(ResponsibilityStore.Entry::cause).orElse(null),
                expiresAt,
                rule,
                family);
    }

    private static String digest(Object content) {
        return RequestHash.of(content.toString());
    }

    private Instant now() {
        return clock.instant().truncatedTo(ChronoUnit.MICROS);
    }
}
