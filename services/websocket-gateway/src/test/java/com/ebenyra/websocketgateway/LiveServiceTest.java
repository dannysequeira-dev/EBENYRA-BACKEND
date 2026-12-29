package com.ebenyra.websocketgateway;

import static org.assertj.core.api.Assertions.assertThat;

import com.ebenyra.common.domain.exceptions.ErrorKind;
import com.ebenyra.common.domain.exceptions.Problem;
import com.ebenyra.websocketgateway.application.Client;
import com.ebenyra.websocketgateway.application.LiveService;
import com.ebenyra.websocketgateway.application.port.LiveViews;
import com.ebenyra.websocketgateway.domain.Change;
import com.ebenyra.websocketgateway.domain.Changes;
import com.ebenyra.websocketgateway.domain.Filter;
import com.ebenyra.websocketgateway.domain.LiveSession;
import com.ebenyra.websocketgateway.domain.Message;
import com.ebenyra.websocketgateway.domain.TickerEntry;
import com.ebenyra.websocketgateway.domain.TickerPage;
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
    private Changes changed;
    private boolean marketsFail;
    private int marketReads;
    private final List<List<UUID>> tickerReads = new ArrayList<>();
    private final List<String> tickerCursors = new ArrayList<>();
    private final java.util.Set<UUID> revoked = new java.util.HashSet<>();

    private final LiveViews views = new LiveViews() {
        @Override
        public Optional<LiveSession> redeem(String ticket) {
            asked++;
            return Optional.empty();
        }

        @Override
        public Optional<Changes> changes(UUID session, String cursor) {
            return Optional.ofNullable(changed);
        }

        @Override
        public Optional<String> markets(UUID session, String eventId) {
            if (marketsFail) {
                throw new Problem(ErrorKind.UNAVAILABLE, "UPSTREAM_UNAVAILABLE", "No answer", true);
            }
            return Optional.of("{\"read\":" + ++marketReads + "}");
        }

        @Override
        public TickerPage ticker(UUID tenantId, UUID bookId, List<UUID> sessions, String cursor) {
            tickerReads.add(sessions);
            tickerCursors.add(cursor);
            return new TickerPage(
                    false,
                    sessions.stream().filter(id -> !revoked.contains(id)).toList(),
                    List.of(new TickerEntry("event", "market", "profile", "{}")),
                    "book.1.1");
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
    void watchesAtDifferentPositionsEachReadTheMarketsAfterTheirOwnChangesAndAFailureKeepsThePosition() {
        List<Message> heard = new ArrayList<>();
        var session =
                new LiveSession(UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(), now.plusSeconds(300), false);
        live.connected("p", session, new Client() {
            @Override
            public void send(Message message) {
                heard.add(message);
            }

            @Override
            public void close(Closing why) {
                throw new AssertionError(why);
            }
        });
        var watch = new Filter(Filter.MARKETS, null, null, null, null, "event", null, null);
        live.subscribe("p", "a", session.tenantId(), session.bookId(), null, watch, "c1");
        live.subscribe("p", "b", session.tenantId(), session.bookId(), null, watch, "c2");
        changed = new Changes(false, List.of(new Change(3, "event", "{}", null, null, null, null, null)), "c3", "now");
        marketsFail = true;
        heard.clear();

        live.tick();

        assertThat(heard).containsExactly(new Message.Stale());
        marketsFail = false;
        heard.clear();
        live.tick();

        assertThat(heard)
                .filteredOn(Message.Delta.class::isInstance)
                .map(Message.Delta.class::cast)
                .extracting(delta -> delta.previousCursor() + " "
                        + delta.changes().getFirst().markets())
                .hasSize(2)
                .satisfies(told ->
                        assertThat(told).anyMatch(one -> one.startsWith("c1 ")).anyMatch(one -> one.startsWith("c2 ")));
        assertThat(marketReads).isEqualTo(2);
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
                new LiveSession(UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(), now.plusSeconds(300), false),
                client);

        live.tick();
        assertThat(closed).isEmpty();
        now = now.plusSeconds(15);
        live.tick();

        assertThat(closed).containsExactly(Client.Closing.IDLE);
    }

    @Test
    void staffAtOnePositionShareOneReadAndOnlyLiveSessionsAreTold() {
        UUID tenant = UUID.randomUUID();
        UUID book = UUID.randomUUID();
        var staff = new LiveService(views, clock, Runnable::run, 200, 200);
        List<List<Message>> told = new ArrayList<>();
        List<Client.Closing> closed = new ArrayList<>();
        List<LiveSession> sessions = new ArrayList<>();
        var ticker = new Filter(Filter.TICKER, null, null, null, null, null, null, null);
        for (int i = 0; i < 100; i++) {
            List<Message> heard = new ArrayList<>();
            var session = new LiveSession(UUID.randomUUID(), tenant, book, now.plusSeconds(300), true);
            told.add(heard);
            sessions.add(session);
            staff.connected("s" + i, session, new Client() {
                @Override
                public void send(Message message) {
                    heard.add(message);
                }

                @Override
                public void close(Closing why) {
                    closed.add(why);
                }
            });
            staff.subscribe("s" + i, "r", tenant, book, null, ticker, "book.1.0");
        }
        revoked.add(sessions.get(0).id());

        staff.tick();

        assertThat(tickerReads).hasSize(1);
        assertThat(closed).containsExactly(Client.Closing.SESSION_ENDED);
        assertThat(told.get(0)).hasSize(1);
        assertThat(told.get(1).getLast()).isInstanceOf(Message.Ticker.class);

        // A player's channel is not a staff session's, nor the ticker a player's.
        staff.subscribe(
                "s1",
                "p",
                tenant,
                book,
                null,
                new Filter(Filter.NAVIGATION, null, null, null, null, null, null, null),
                "c");
        assertThat(told.get(1).getLast()).isEqualTo(new Message.Refused("p", null, "FORBIDDEN"));
    }

    @Test
    void aRefusedOrOverlongTickerCursorIsRemovedAndCannotHoldBackTheOthers() {
        UUID tenant = UUID.randomUUID();
        UUID book = UUID.randomUUID();
        var staff = new LiveService(views, clock, Runnable::run, 20, 20);
        var ticker = new Filter(Filter.TICKER, null, null, null, null, null, null, null);
        List<Message> heard = new ArrayList<>();
        var client = new Client() {
            @Override
            public void send(Message message) {
                heard.add(message);
            }

            @Override
            public void close(Closing why) {
                // Not expected.
            }
        };
        staff.connected("s", new LiveSession(UUID.randomUUID(), tenant, book, now.plusSeconds(300), true), client);
        staff.subscribe("s", "long", tenant, book, null, ticker, "x".repeat(129));
        assertThat(heard.getLast()).isEqualTo(new Message.Refused("long", null, "INVALID_CURSOR"));

        // Four old positions and one at the head: the head is read in the first round.
        for (int i = 1; i <= 5; i++) {
            staff.subscribe("s", "r" + i, tenant, book, null, ticker, "book.1." + (i * 10));
        }
        staff.tick();

        assertThat(tickerCursors).hasSize(4).contains("book.1.50", "book.1.10");
    }
}
