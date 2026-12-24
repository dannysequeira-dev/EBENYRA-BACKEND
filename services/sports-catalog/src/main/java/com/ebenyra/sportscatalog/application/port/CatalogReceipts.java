package com.ebenyra.sportscatalog.application.port;

import com.ebenyra.sportscatalog.domain.CatalogSnapshot;
import java.util.Optional;
import java.util.UUID;

/** Makes a repeated command answer as the first one did, within the transaction of its effect. */
public interface CatalogReceipts {

    /**
     * Claims the key for this command. Empty when the claim is new; the first answer when the same command was
     * already applied. A key that was used for another command is refused.
     */
    Optional<CatalogSnapshot> claim(UUID tenantId, String key, String requestHash);

    /** Keeps the answer of the command that claimed the key. */
    void complete(UUID tenantId, String key, CatalogSnapshot answer);
}
