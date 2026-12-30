package com.ebenyra.tenancypolicy.application.port;

import com.ebenyra.tenancypolicy.domain.DomainProof;

/** Looks up the challenge that a tenant publishes under its host. It opens no address that a tenant supplied. */
public interface HostProof {

    /** Bounded in time, and called outside any transaction. */
    DomainProof.Lookup lookup(String host, String challenge);
}
