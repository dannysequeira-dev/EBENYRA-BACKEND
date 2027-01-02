package com.ebenyra.playeraccount.application;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * What a command answers, and what its repeat answers again.
 *
 * @param pending true when a second person has to approve before anything changes
 */
public record Answer(boolean pending, Map<String, String> body) {

    public Answer {
        body = Collections.unmodifiableMap(new LinkedHashMap<>(body));
    }

    /** Names and values in pairs; a null value is left out. */
    public static Answer done(Object... pairs) {
        return new Answer(false, map(pairs));
    }

    static Map<String, String> map(Object... pairs) {
        Map<String, String> map = new LinkedHashMap<>();
        for (int i = 0; i < pairs.length; i += 2) {
            if (pairs[i + 1] != null) {
                map.put((String) pairs[i], pairs[i + 1].toString());
            }
        }
        return map;
    }
}
