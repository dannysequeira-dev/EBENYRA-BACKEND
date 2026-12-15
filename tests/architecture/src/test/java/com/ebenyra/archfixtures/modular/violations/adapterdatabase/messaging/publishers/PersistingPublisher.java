package com.ebenyra.archfixtures.modular.violations.adapterdatabase.messaging.publishers;

import jakarta.persistence.EntityManager;

public final class PersistingPublisher {

    public void publish(EntityManager entities) {
        entities.flush();
    }
}
