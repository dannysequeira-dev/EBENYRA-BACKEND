package com.ebenyra.tenancypolicy.adapter.out.hostproof;

import com.ebenyra.tenancypolicy.application.port.HostProof;
import com.ebenyra.tenancypolicy.domain.DomainProof;

/**
 * No DNS is read. Without a configured synthetic suffix nothing is ever verified, and a failure counts as ours. With
 * one, which only an isolated sandbox may set, every host under the suffix counts as publishing its challenge.
 */
public class SandboxHostProof implements HostProof {

    private final String suffix;

    public SandboxHostProof(String suffix) {
        this.suffix = suffix == null || suffix.isBlank() ? null : "." + suffix;
    }

    @Override
    public DomainProof.Lookup lookup(String host, String challenge) {
        if (suffix == null) {
            return DomainProof.Lookup.OUTAGE;
        }
        return host.endsWith(suffix) ? DomainProof.Lookup.MATCH : DomainProof.Lookup.NO_ANSWER;
    }
}
