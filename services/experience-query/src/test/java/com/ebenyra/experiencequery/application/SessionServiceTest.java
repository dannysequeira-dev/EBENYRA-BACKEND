package com.ebenyra.experiencequery.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.ebenyra.common.application.ports.UnitOfWork;
import com.ebenyra.common.domain.exceptions.Problem;
import com.ebenyra.common.domain.valueobjects.Scope;
import com.ebenyra.experiencequery.adapter.out.auth.ConfiguredIssuers;
import com.ebenyra.experiencequery.application.port.SessionStore;
import com.ebenyra.experiencequery.domain.RealtimeSession;
import com.ebenyra.infrastructure.platform.ServiceAuthProperties;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Supplier;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

/** A session ends with its time and with the credential that opened it. */
class SessionServiceTest {

    private static final Instant NOW = Instant.parse("2026-01-01T00:00:00Z");
    private static final Scope SCOPE = new Scope(UUID.randomUUID(), UUID.randomUUID());
    private static final String CREDENTIAL = "synthetic-player-token";

    private final SessionStore store = mock(SessionStore.class);

    private static ConfiguredIssuers issuers(String digest, Instant expiresAt, Scope scope) {
        var client = new ServiceAuthProperties.Client(
                digest,
                null,
                List.of("experience:read"),
                List.of(scope.tenantId() + "/" + scope.bookId()),
                false,
                expiresAt);
        return new ConfiguredIssuers(new ServiceAuthProperties(Map.of("player", client)));
    }

    @SuppressWarnings("unchecked")
    private SessionService service(ConfiguredIssuers issuers, Instant now) {
        UnitOfWork transaction = mock(UnitOfWork.class);
        when(transaction.snapshot(any())).thenAnswer(call -> ((Supplier<Object>) call.getArgument(0)).get());
        return new SessionService(store, issuers, transaction, Clock.fixed(now, ZoneOffset.UTC));
    }

    @Test
    void aSessionIsRefusedOnceItsTimeItsCredentialOrItsBookIsGone() {
        var good = issuers("unused", null, SCOPE);
        String digest = good.fingerprint(CREDENTIAL);
        var session = new RealtimeSession(
                UUID.randomUUID(),
                SCOPE,
                "player",
                digest,
                NOW.plusSeconds(300),
                null,
                RealtimeSession.Audience.PLAYER);
        when(store.find(session.id())).thenReturn(Optional.of(session));

        assertThat(service(issuers(digest, null, SCOPE), NOW).require(session.id()))
                .isEqualTo(session);
        for (var gone : List.of(
                service(issuers(digest, null, SCOPE), NOW.plusSeconds(300)),
                service(issuers(good.fingerprint("rotated"), null, SCOPE), NOW),
                service(issuers(digest, NOW, SCOPE), NOW),
                service(issuers(digest, null, new Scope(SCOPE.tenantId(), UUID.randomUUID())), NOW))) {
            assertThatThrownBy(() -> gone.require(session.id())).isInstanceOf(Problem.class);
        }
    }

    @Test
    void aTicketHoldsForHalfAMinuteAndASessionForFive() {
        var transaction = mock(UnitOfWork.class);
        var service = new SessionService(
                store, issuers("unused", null, SCOPE), transaction, Clock.fixed(NOW, ZoneOffset.UTC));
        org.mockito.Mockito.doAnswer(call -> {
                    ((Runnable) call.getArgument(0)).run();
                    return null;
                })
                .when(transaction)
                .run(any());

        var opened = service.open(SCOPE, "player", CREDENTIAL, RealtimeSession.Audience.PLAYER);

        assertThat(opened.ticketExpiresAt()).isEqualTo(NOW.plusSeconds(30));
        assertThat(opened.expiresAt()).isEqualTo(NOW.plusSeconds(300));
        var kept = ArgumentCaptor.forClass(RealtimeSession.class);
        verify(store).open(kept.capture(), anyString(), any());
        assertThat(kept.getValue().credentialSha256()).hasSize(64).doesNotContain(CREDENTIAL);
    }
}
