package com.ebenyra.archfixtures.modular.violations.relayrecovery.messaging.outbox.relay;

import com.ebenyra.archfixtures.modular.violations.relayrecovery.domain.service.ports.input.service.RestoreApplicationService;

public final class RestoringRelay {

    public void tick(RestoreApplicationService service) {
        service.restore();
    }
}
