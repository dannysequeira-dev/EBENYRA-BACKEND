package com.ebenyra.tenancypolicy.domain;

import java.time.Duration;
import java.time.Instant;

/** What a lookup does to a binding (contract, domain proof). */
public final class DomainProof {

    /** The longest time that states stay while our own resolution is faulty. */
    public static final Duration OUTAGE_LIMIT = Duration.ofHours(6);

    public static final Duration COOLING = Duration.ofDays(30);

    /** How long a claim may wait for its proof. */
    public static final Duration CLAIM_LIFE = Duration.ofDays(7);

    public static final Duration RECHECK = Duration.ofHours(1);

    public enum Lookup {
        MATCH,
        /** A wrong or missing record in an authoritative answer, confirmed by a second resolver. */
        MISMATCH,
        /** No answer for this host while the control domains answer. */
        NO_ANSWER,
        /** The control domains do not answer either: the fault is ours. */
        OUTAGE
    }

    private DomainProof() {}

    public static DomainBinding after(DomainBinding binding, Lookup lookup, Instant now) {
        if (binding.state() == DomainState.RELEASED) {
            return binding;
        }
        DomainState failed = binding.state() == DomainState.VERIFIED ? DomainState.FAILING : binding.state();
        return switch (lookup) {
            case MATCH -> next(binding, DomainState.VERIFIED, now, null, null);
            case MISMATCH -> next(binding, failed, now, null, null);
            case NO_ANSWER ->
                binding.noAnswerSince() == null
                        ? next(binding, binding.state(), now, now, null)
                        : next(binding, failed, now, binding.noAnswerSince(), null);
            case OUTAGE -> {
                Instant since = binding.outageSince() == null ? now : binding.outageSince();
                boolean exhausted = !now.isBefore(since.plus(OUTAGE_LIMIT));
                yield next(binding, exhausted ? failed : binding.state(), now, binding.noAnswerSince(), since);
            }
        };
    }

    private static DomainBinding next(
            DomainBinding from, DomainState state, Instant now, Instant noAnswerSince, Instant outageSince) {
        return new DomainBinding(
                from.tenantId(),
                from.id(),
                from.host(),
                from.brandId(),
                state,
                from.challenge(),
                state == from.state() ? from.version() : from.version() + 1,
                null,
                now,
                noAnswerSince,
                outageSince);
    }
}
