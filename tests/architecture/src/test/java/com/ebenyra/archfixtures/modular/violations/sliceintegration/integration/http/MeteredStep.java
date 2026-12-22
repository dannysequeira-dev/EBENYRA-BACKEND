package com.ebenyra.archfixtures.modular.violations.sliceintegration.integration.http;

import com.ebenyra.archfixtures.modular.violations.sliceintegration.integration.metrics.StepMeter;

public final class MeteredStep {

    public long read(StepMeter other) {
        return other.value();
    }
}
