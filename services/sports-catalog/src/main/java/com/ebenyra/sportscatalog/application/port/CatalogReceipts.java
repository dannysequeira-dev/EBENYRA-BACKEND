package com.ebenyra.sportscatalog.application.port;

import java.util.Optional;
import java.util.UUID;

/** Makes a repeated command answer as the first one did, within the transaction of its effect. */
public interface CatalogReceipts {

    record Result(UUID entryId, int revision) {}

    /**
     * Claims the key for this command. Empty when the claim is new; the earlier result when the same command was
     * already applied. A key that was used for another command is refused.
     */
    Optional<Result> claim(UUID tenantId, String key, String requestHash);

    void complete(UUID tenantId, String key, Result result);
}
