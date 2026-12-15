package com.ebenyra.archfixtures.modular.violations.drivingadapter.integration.notify;

import com.ebenyra.archfixtures.modular.violations.drivingadapter.domain.service.ports.input.service.TallyApplicationService;

public final class CommandingClient {

    public void command(TallyApplicationService tallies) {
        tallies.handle();
    }
}
