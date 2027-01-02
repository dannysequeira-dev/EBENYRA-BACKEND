package com.ebenyra.playeraccount.application;

import com.ebenyra.playeraccount.domain.Account;
import com.ebenyra.playeraccount.domain.Principal;
import com.ebenyra.playeraccount.domain.Restriction;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Predicate;
import java.util.stream.Collectors;

/**
 * What a reader sees of an account. Why an account is restricted or was closed is shown only to staff who hold the
 * permission of that class. A player sees the state, what is blocked and a neutral code; so does other staff.
 */
final class Views {

    static final String UNDISCLOSED = "NOT_DISCLOSED";

    /** The causes of history that the service writes itself and that tell no reason of another person. */
    private static final Set<String> OWN_CAUSES =
            Set.of("JOINED", "SELF_PROTECTION", "PROFILE", "LIFTED", "REOPENED", "BY_PLAYER", "BY_STAFF");

    private Views() {}

    /** The classes whose reasons a member of staff reads. */
    static Predicate<Restriction.Level> readableBy(Principal staff) {
        return level -> staff.has(StaffService.classPermission(level));
    }

    /** Without the reason of a closure: a list never carries one. */
    static Map<String, Object> account(
            Account account, boolean held, boolean protectionUnknown, Predicate<Restriction.Level> readable) {
        Map<String, Object> view = new LinkedHashMap<>();
        view.put("accountId", account.id());
        view.put("bookId", account.bookId());
        view.put("number", account.number());
        view.put("state", account.state());
        view.put("version", account.version());
        view.put("recoveryHold", held);
        view.put("protectionUnknown", protectionUnknown);
        if (account.closed()) {
            boolean hidden =
                    account.closedBy() == Account.ClosedBy.PROTECTIVE && !readable.test(Restriction.Level.PROTECTIVE);
            view.put("closedBy", hidden ? UNDISCLOSED : account.closedBy());
            // No owner of balances or open wagers can be asked yet; closing ends no obligation.
            view.put("obligations", "UNKNOWN");
        }
        return view;
    }

    /**
     * A reason that staff may have written has no class of its own, so it takes the compliance or the protective one;
     * so does a closure that the player asked for and staff decided.
     */
    static String closedReason(
            Account account,
            List<Restriction> restrictions,
            boolean staffDecided,
            Predicate<Restriction.Level> readable) {
        boolean protective =
                account.closedBy() == Account.ClosedBy.PROTECTIVE && !readable.test(Restriction.Level.PROTECTIVE);
        boolean staffWrote = (account.closedBy() != Account.ClosedBy.BY_PLAYER || staffDecided)
                && !readable.test(Restriction.Level.COMPLIANCE)
                && !readable.test(Restriction.Level.PROTECTIVE);
        boolean restricted = restrictions.stream()
                .anyMatch(item ->
                        item.open() && item.level() != Restriction.Level.COMMERCIAL && !readable.test(item.level()));
        return protective || staffWrote || restricted ? UNDISCLOSED : account.closedReason();
    }

    static List<Map<String, Object>> restrictions(
            List<Restriction> restrictions, Predicate<Restriction.Level> readable) {
        return restrictions.stream()
                .filter(Restriction::open)
                .map(item -> {
                    Map<String, Object> view = new LinkedHashMap<>();
                    view.put("restrictionId", item.id());
                    view.put("kind", item.kind());
                    view.put("class", item.level());
                    view.put("operations", item.operations().stream().sorted().toList());
                    view.put("reasonCode", readable.test(item.level()) ? item.reasonCode() : UNDISCLOSED);
                    return view;
                })
                .toList();
    }

    /** What the player sees: what is blocked, and neither class nor reason. */
    static List<Map<String, Object>> blocked(List<Restriction> restrictions) {
        return restrictions.stream()
                .filter(Restriction::open)
                .map(item -> {
                    Map<String, Object> view = new LinkedHashMap<>();
                    view.put("operations", item.operations().stream().sorted().toList());
                    view.put("reasonCode", UNDISCLOSED);
                    return view;
                })
                .toList();
    }

    static List<Map<String, Object>> ownHistory(List<Map<String, Object>> history) {
        return causes(history, OWN_CAUSES::contains);
    }

    /** A cause that is the reason code of a restriction of a class that the reader does not hold is neutral. */
    static List<Map<String, Object>> history(
            List<Map<String, Object>> history, List<Restriction> restrictions, Predicate<Restriction.Level> readable) {
        Set<String> hidden = restrictions.stream()
                .filter(item -> !readable.test(item.level()))
                .map(Restriction::reasonCode)
                .collect(Collectors.toSet());
        if (!readable.test(Restriction.Level.PROTECTIVE)) {
            hidden.add(Account.ClosedBy.PROTECTIVE.name());
        }
        return causes(history, cause -> !hidden.contains(cause));
    }

    private static List<Map<String, Object>> causes(List<Map<String, Object>> history, Predicate<String> shown) {
        return history.stream()
                .map(entry -> {
                    Map<String, Object> view = new LinkedHashMap<>(entry);
                    if (!shown.test(String.valueOf(entry.get("cause")))) {
                        view.put("cause", UNDISCLOSED);
                    }
                    return view;
                })
                .toList();
    }
}
