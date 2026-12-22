package com.ebenyra.recoverycontrol.application;

import com.ebenyra.common.recoverytrust.CanonicalStatement;
import java.util.List;

/** The bodies of control log entries, in the canonical form of statements. They carry no secret. */
final class LogEntries {

    private static final String PREFIX = "ebenyra-recovery-log-";

    private LogEntries() {}

    static CanonicalStatement.Field field(String name, Object value) {
        return new CanonicalStatement.Field(name, value.toString());
    }

    static byte[] of(String kind, CanonicalStatement.Field... fields) {
        return new CanonicalStatement(PREFIX + kind + "/1", List.of(fields)).bytes();
    }
}
