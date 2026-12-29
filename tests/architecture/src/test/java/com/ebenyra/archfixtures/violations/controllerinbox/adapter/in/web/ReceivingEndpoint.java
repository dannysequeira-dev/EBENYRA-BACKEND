package com.ebenyra.archfixtures.violations.controllerinbox.adapter.in.web;

import com.ebenyra.infrastructure.outbox.Inbox;

public final class ReceivingEndpoint {

    public boolean receives(Inbox inbox) {
        return inbox != null;
    }
}
