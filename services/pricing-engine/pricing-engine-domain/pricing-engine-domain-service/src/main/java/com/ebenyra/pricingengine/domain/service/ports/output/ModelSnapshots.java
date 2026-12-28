package com.ebenyra.pricingengine.domain.service.ports.output;

import com.ebenyra.pricingengine.domain.service.dto.message.ModelSnapshot;
import java.util.UUID;

/** A bounded read of the model owner. A version that it will not give for this event revision is thrown. */
public interface ModelSnapshots {

    /** The newest approved version of a model that covers a revision of the event; refused when there is none. */
    int covering(UUID tenantId, UUID bookId, UUID modelId, int eventRevision);

    ModelSnapshot require(UUID tenantId, UUID bookId, UUID modelId, int version, int eventRevision);
}
