package com.ebenyra.archfixtures.modular.violations.scheduling.application.scheduling;

import com.ebenyra.archfixtures.modular.violations.scheduling.domain.service.ports.input.service.RestoreApplicationService;

public final class RestoringWorker {

    public void tick(RestoreApplicationService service) {
        service.restore();
    }
}
