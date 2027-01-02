package com.ebenyra.tradingoperations.application.port;

import com.ebenyra.common.domain.valueobjects.Scope;
import com.ebenyra.tradingoperations.domain.Attribution;
import com.ebenyra.tradingoperations.domain.LineProfile;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/** The append-only versions of the profiles of a book. */
public interface LineProfileStore {

    /** Held until the transaction ends, so that concurrent changes of a book's profiles are judged one at a time. */
    void orderChanges(Scope scope);

    Optional<LineProfile> latest(Scope scope, UUID profileId);

    /** The newest version of each profile. */
    List<LineProfile> all(Scope scope);

    void add(Scope scope, LineProfile profile, Attribution by);
}
