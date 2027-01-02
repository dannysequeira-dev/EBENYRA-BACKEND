package com.ebenyra.playeraccount.domain;

import com.ebenyra.common.domain.exceptions.Problem;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;

/** The rules of the states, restrictions and reopening of an account. */
public final class AccountRules {

    private static final Pattern OPERATION = Pattern.compile("[A-Z][A-Z0-9_]{1,39}");

    private AccountRules() {}

    /** Closed stays closed; otherwise a suspension wins over a restriction, and a restriction over nothing. */
    public static Account.State state(Account account, List<Restriction> restrictions) {
        if (account.closed()) {
            return Account.State.CLOSED;
        }
        List<Restriction> open = restrictions.stream().filter(Restriction::open).toList();
        if (open.stream().anyMatch(item -> item.kind() == Restriction.Kind.SUSPENSION)) {
            return Account.State.SUSPENDED;
        }
        return open.isEmpty() ? Account.State.OPEN : Account.State.RESTRICTED;
    }

    /** Opened in an earlier epoch and its book not yet released: read-only, apart from taking away. */
    public static boolean held(Account account, long epoch, boolean released) {
        return account.openedEpoch() < epoch && !released;
    }

    /**
     * After any restore what was placed after the backup is lost, also after the release, and an identity that joins
     * again leaves no trace of it. So it is unknown for every account, new ones included, until a copy of the
     * protections outside this database exists (F012-03).
     */
    public static boolean protectionUnknown(long epoch) {
        return epoch > 1;
    }

    public static void requireNotHeld(boolean held) {
        if (held) {
            throw Problem.conflict("RECOVERY_HOLD", "The account is on hold since a restore");
        }
    }

    public static void requireLiftable(Restriction restriction) {
        if (!restriction.open()) {
            throw Problem.conflict("ALREADY_LIFTED", "The restriction was lifted");
        }
        if (restriction.level() != Restriction.Level.COMMERCIAL) {
            throw Problem.conflict("RESTRICTED_BY_OWNER", "Nobody releases this restriction");
        }
    }

    /**
     * @param restrictions every restriction of the account, lifted ones included
     * @param protectedIdentity whether the identity has a protective case or request
     */
    public static void requireReopenable(Account account, List<Restriction> restrictions, boolean protectedIdentity) {
        if (!account.closed()) {
            throw Problem.conflict("NOT_CLOSED", "The account is not closed");
        }
        if (account.closedBy() != Account.ClosedBy.BY_STAFF
                || protectedIdentity
                || restrictions.stream()
                        .anyMatch(item -> item.open() && item.level() != Restriction.Level.COMMERCIAL)) {
            throw Problem.conflict("NOT_REOPENABLE", "This account is never reopened");
        }
    }

    public static Set<String> operations(Set<String> named) {
        if (named == null || named.isEmpty() || named.size() > 16) {
            throw Problem.invalid("INVALID_OPERATIONS", "Name between 1 and 16 operations, or ALL");
        }
        if (!named.stream()
                .allMatch(name -> name != null && OPERATION.matcher(name).matches() || Restriction.ALL.equals(name))) {
            throw Problem.invalid("INVALID_OPERATIONS", "An operation is not valid");
        }
        return named;
    }
}
