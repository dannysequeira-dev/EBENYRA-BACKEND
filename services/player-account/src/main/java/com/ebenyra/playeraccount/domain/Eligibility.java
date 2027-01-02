package com.ebenyra.playeraccount.domain;

import java.util.Comparator;
import java.util.List;

/**
 * The composition of what authorities say about one operation of an account. The first outcome in the order of
 * {@link Outcome} wins; S03 never replaces an answer of another authority.
 */
public final class Eligibility {

    public static final String NOT_MATERIALIZED = "NOT_MATERIALIZED";

    public enum Outcome {
        DENIED,
        EXPIRED,
        UNKNOWN,
        UNAVAILABLE,
        PERMITTED
    }

    public record Check(String authority, Outcome outcome, String code, String version, String validUntil) {}

    private Eligibility() {}

    /** Nothing checked is not a permission. */
    public static Outcome combine(List<Check> checks) {
        return checks.stream()
                .map(Check::outcome)
                .min(Comparator.naturalOrder())
                .orElse(Outcome.UNAVAILABLE);
    }

    /**
     * What an authority that is not S03 said. Until S04, S05 and S18 exist no answer of theirs is a permission: a
     * {@code PERMITTED} is treated as not materialized (C4 clarification 6).
     */
    public static Check remote(Check answer) {
        return answer.outcome() == Outcome.PERMITTED
                ? new Check(answer.authority(), Outcome.UNAVAILABLE, NOT_MATERIALIZED, null, null)
                : answer;
    }

    /**
     * The own part of S03. A denial to wager never traps funds: each operation is answered apart, and only a
     * restriction that names it denies a withdrawal.
     */
    public static Check own(
            Account account, List<Restriction> restrictions, boolean protectionUnknown, String operation) {
        String version = Long.toString(account.version());
        boolean withdrawal = "WITHDRAW".equals(operation);
        boolean restricted = restrictions.stream()
                .filter(Restriction::open)
                .anyMatch(item -> item.covers(operation)
                        && (!withdrawal || item.operations().contains(operation)));
        if (account.closed() && !withdrawal) {
            return new Check("S03", Outcome.DENIED, "ACCOUNT_CLOSED", version, null);
        }
        if (restricted) {
            return new Check("S03", Outcome.DENIED, "RESTRICTED", version, null);
        }
        return protectionUnknown
                ? new Check("S03", Outcome.UNKNOWN, "PROTECTION_UNKNOWN", version, null)
                : new Check("S03", Outcome.PERMITTED, null, version, null);
    }
}
