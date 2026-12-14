package com.ebenyra.archfixtures.violations.schedulingrecovery.adapter.in.scheduling;

import com.ebenyra.archfixtures.violations.schedulingrecovery.application.ReassertionService;

/** The package that the rule did not select before: {@code scheduling}. */
public final class ReassertingWorker {

    public void tick(ReassertionService service) {
        service.reassert();
    }
}
