package com.ebenyra.archfixtures.violations.controlleroutbox.adapter.in.web;

import com.ebenyra.infrastructure.outbox.Outbox;

public final class PublishingEndpoint {

    public boolean publishes(Outbox outbox) {
        return outbox != null;
    }
}
