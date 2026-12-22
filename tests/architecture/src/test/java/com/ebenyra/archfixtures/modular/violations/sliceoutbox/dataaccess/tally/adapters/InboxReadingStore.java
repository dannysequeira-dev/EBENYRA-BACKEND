package com.ebenyra.archfixtures.modular.violations.sliceoutbox.dataaccess.tally.adapters;

import com.ebenyra.archfixtures.modular.violations.sliceoutbox.dataaccess.inbox.TallyInbox;

public final class InboxReadingStore {

    public long read(TallyInbox other) {
        return other.value();
    }
}
