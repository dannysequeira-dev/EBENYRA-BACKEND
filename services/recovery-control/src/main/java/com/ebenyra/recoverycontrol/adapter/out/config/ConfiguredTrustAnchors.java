package com.ebenyra.recoverycontrol.adapter.out.config;

import com.ebenyra.recoverycontrol.application.port.TrustAnchors;
import com.ebenyra.recoverycontrol.domain.AcceptedRoots;
import java.util.List;
import java.util.Set;

/** Root fingerprints as configured at startup. An unusable set stops the service. */
public class ConfiguredTrustAnchors implements TrustAnchors {

    private final AcceptedRoots accepted;

    public ConfiguredTrustAnchors(List<String> technicalFingerprints, List<String> financialFingerprints) {
        this.accepted = new AcceptedRoots(Set.copyOf(technicalFingerprints), Set.copyOf(financialFingerprints));
    }

    @Override
    public AcceptedRoots accepted() {
        return accepted;
    }
}
