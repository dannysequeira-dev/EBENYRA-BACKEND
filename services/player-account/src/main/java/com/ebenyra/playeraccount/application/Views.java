package com.ebenyra.playeraccount.application;

import com.ebenyra.playeraccount.domain.Account;
import com.ebenyra.playeraccount.domain.Restriction;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** What a reader sees of an account. */
final class Views {

    private Views() {}

    static Map<String, Object> account(Account account, boolean held, boolean protectionUnknown) {
        Map<String, Object> view = new LinkedHashMap<>();
        view.put("accountId", account.id());
        view.put("bookId", account.bookId());
        view.put("number", account.number());
        view.put("state", account.state());
        view.put("version", account.version());
        view.put("recoveryHold", held);
        view.put("protectionUnknown", protectionUnknown);
        if (account.closed()) {
            view.put("closedBy", account.closedBy());
            view.put("closedReason", account.closedReason());
            // No owner of balances or open wagers can be asked yet; closing ends no obligation.
            view.put("obligations", "UNKNOWN");
        }
        return view;
    }

    static List<Map<String, Object>> restrictions(List<Restriction> restrictions) {
        return restrictions.stream()
                .filter(Restriction::open)
                .map(item -> {
                    Map<String, Object> view = new LinkedHashMap<>();
                    view.put("restrictionId", item.id());
                    view.put("kind", item.kind());
                    view.put("class", item.level());
                    view.put("operations", item.operations().stream().sorted().toList());
                    view.put("reasonCode", item.reasonCode());
                    return view;
                })
                .toList();
    }
}
