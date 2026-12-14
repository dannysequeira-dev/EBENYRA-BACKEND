package com.ebenyra.archfixtures.modular.violations.slicemessaging.messaging.listeners;

import com.ebenyra.archfixtures.modular.violations.slicemessaging.messaging.publishers.Forwarder;

public final class ForwardingListener {

    public long read(Forwarder other) {
        return other.value();
    }
}
