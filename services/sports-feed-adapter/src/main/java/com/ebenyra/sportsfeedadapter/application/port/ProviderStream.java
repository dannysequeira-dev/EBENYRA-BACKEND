package com.ebenyra.sportsfeedadapter.application.port;

import com.ebenyra.sportsfeedadapter.domain.ProviderMessage;
import java.util.List;

/** A configured provider that is pulled from. The adapter maps the provider's own form to the contract. */
public interface ProviderStream {

    /** A bounded batch after the cursor, in the provider's order; the cursor is null for the start. */
    List<ProviderMessage> read(String afterCursor);
}
