package com.ebenyra.recoverycontrol.domain;

import java.util.Locale;
import java.util.Optional;

/**
 * The financial services that a recovery covers, each with its own database. They are declared in the
 * order in which a coordinated backup dumps them: owners before Transactions. An owner effect always
 * follows Transactions' record of its operation, so a later dump of Transactions holds every
 * operation that an earlier owner dump names.
 */
public enum Participant {
    LEDGER,
    WALLET,
    TRANSACTIONS,
    RECONCILIATION;

    /** The name in credentials, manifests and statements. */
    public String code() {
        return name().toLowerCase(Locale.ROOT);
    }

    public static Optional<Participant> of(String code) {
        for (Participant participant : values()) {
            if (participant.code().equals(code)) {
                return Optional.of(participant);
            }
        }
        return Optional.empty();
    }
}
