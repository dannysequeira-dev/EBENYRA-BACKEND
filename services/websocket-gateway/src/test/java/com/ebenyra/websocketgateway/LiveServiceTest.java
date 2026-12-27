package com.ebenyra.websocketgateway;

import static org.assertj.core.api.Assertions.assertThat;

import com.ebenyra.common.domain.exceptions.Problem;
import com.ebenyra.websocketgateway.application.Client;
import com.ebenyra.websocketgateway.application.LiveService;
import com.ebenyra.websocketgateway.application.port.LiveViews;
import com.ebenyra.websocketgateway.domain.Changes;
import com.ebenyra.websocketgateway.domain.LiveSession;
import com.ebenyra.websocketgateway.domain.Message;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/** What bounds handshakes, and what ends a connection that reads nothing. */
class LiveServiceTest {

    private Instant now = Instant.parse("2026-01-01T00:00:00Z");

    private final Clock clock = new Clock() {
        @Override
        public ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return this;
        }

        @Override
        public Instant instant() {
            return now;
        }
    };

    private int asked;

    private final LiveViews views = new LiveViews() {
        @Override
        public Optional<LiveSession> redeem(String ticket) {
            asked++;
            return Optional.empty();
        }

        @Override
        public Optional<Changes> changes(UUID session, String cursor) {
            return Optional.empty();
        }
    };

    private final LiveService live = new LiveService(views, clock, Runnable::run, 10, 10);

    private String handshake() {
        try {
            live.admit("unknown");
            return "admitted";
        } catch (Problem refused) {
            return refused.code();
        }
    }

    @Test
    void onlySoManyHandshakesASecondReachTheView() {
        for (int i = 0; i < 20; i++) {
            assertThat(handshake()).isEqualTo("NOT_FOUND");
        }

        assertThat(handshake()).isEqualTo("BUSY");
        assertThat(asked).isEqualTo(20);
        now = now.plusSeconds(1);
        assertThat(handshake()).isEqualTo("NOT_FOUND");
    }

    @Test
    void aConnectionWithoutASubscriptionIsClosed() {
        List<Client.Closing> closed = new ArrayList<>();
        var client = new Client() {
            @Override
            public void send(Message message) {
                // Nothing is expected to be said.
            }

            @Override
            public void close(Closing why) {
                closed.add(why);
            }
        };
        live.connected(
                "c1",
                new LiveSession(UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(), now.plusSeconds(300)),
                client);

        live.tick();
        assertThat(closed).isEmpty();
        now = now.plusSeconds(15);
        live.tick();

        assertThat(closed).containsExactly(Client.Closing.IDLE);
    }
}
