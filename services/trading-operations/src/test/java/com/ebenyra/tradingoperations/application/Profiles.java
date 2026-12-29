package com.ebenyra.tradingoperations.application;

import static org.mockito.Mockito.mock;

import com.ebenyra.tradingoperations.application.port.LineProfileStore;
import com.ebenyra.tradingoperations.domain.LineProfile;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

final class Profiles {

    private Profiles() {}

    static LineProfileStore anyIsRegistered() {
        return mock(
                LineProfileStore.class,
                call -> Optional.of(new LineProfile(
                        UUID.randomUUID(),
                        LineProfile.Kind.ALTERNATE,
                        "test",
                        1,
                        true,
                        "test",
                        "test",
                        Instant.EPOCH)));
    }
}
