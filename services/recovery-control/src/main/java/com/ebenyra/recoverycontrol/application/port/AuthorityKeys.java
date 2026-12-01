package com.ebenyra.recoverycontrol.application.port;

import com.ebenyra.recoverycontrol.domain.AuthorityKey;
import java.util.List;

/** Every authority key ever registered, including those that a later document no longer lists. */
public interface AuthorityKeys {

    List<AuthorityKey> all();

    /** @param trustVersion the document that introduced the keys */
    void register(List<AuthorityKey> keys, int trustVersion);
}
