package com.ebenyra.archfixtures.modular.violations.drivingadapter.messaging.publishers;

import com.ebenyra.archfixtures.modular.violations.drivingadapter.domain.service.ports.input.service.TallyApplicationService;

public final class CommandingPublisher {

    public void command(TallyApplicationService tallies) {
        tallies.handle();
    }
}
