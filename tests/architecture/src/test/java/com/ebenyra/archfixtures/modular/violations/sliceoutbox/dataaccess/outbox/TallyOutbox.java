package com.ebenyra.archfixtures.modular.violations.sliceoutbox.dataaccess.outbox;

import com.ebenyra.archfixtures.modular.violations.sliceoutbox.dataaccess.tally.entities.TallyRow;

public final class TallyOutbox {

    public long read(TallyRow other) {
        return other.value();
    }
}
