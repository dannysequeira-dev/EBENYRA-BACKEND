package com.ebenyra.archfixtures.modular.violations.drivingadapter.dataaccess.tally.adapters;

import com.ebenyra.archfixtures.modular.violations.drivingadapter.domain.service.ports.input.service.TallyApplicationService;

public final class CommandingStore {

    public void command(TallyApplicationService tallies) {
        tallies.handle();
    }
}
