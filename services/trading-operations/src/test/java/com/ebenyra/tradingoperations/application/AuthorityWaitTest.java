package com.ebenyra.tradingoperations.application;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.ebenyra.common.domain.exceptions.ErrorKind;
import com.ebenyra.common.domain.exceptions.Problem;
import com.ebenyra.common.domain.valueobjects.Scope;
import com.ebenyra.tradingoperations.application.port.FamilyStore;
import com.ebenyra.tradingoperations.application.port.FollowStore;
import com.ebenyra.tradingoperations.application.port.InstructionFacts;
import com.ebenyra.tradingoperations.application.port.InstructionStore;
import com.ebenyra.tradingoperations.application.port.LockStore;
import com.ebenyra.tradingoperations.application.port.MarketDefinitions;
import com.ebenyra.tradingoperations.application.port.PersonAuthority;
import com.ebenyra.tradingoperations.application.port.Pricing;
import com.ebenyra.tradingoperations.application.port.Publications;
import com.ebenyra.tradingoperations.domain.EventControl;
import com.ebenyra.tradingoperations.domain.FollowOrigin;
import com.ebenyra.tradingoperations.domain.FollowRule;
import com.ebenyra.tradingoperations.domain.Instruction;
import com.ebenyra.tradingoperations.domain.MarketChange;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/** Waiting for authority, or for the publication fence, has an end: nothing old goes live afterwards (F012-02). */
class AuthorityWaitTest {

    private static final Instant NOW = Instant.parse("2026-12-27T12:00:00Z");
    private static final Scope SCOPE = new Scope(UUID.randomUUID(), UUID.randomUUID());
    private static final UUID PROFILE = UUID.randomUUID();
    private static final UUID EVENT = UUID.randomUUID();
    private static final UUID MARKET = UUID.randomUUID();

    private final InstructionStore store = mock(InstructionStore.class);
    private final FollowStore follows = mock(FollowStore.class);
    private final Pricing pricing = mock(Pricing.class);
    private final Publications publications = mock(Publications.class);
    private PersonAuthority.Answer answer = PersonAuthority.Answer.AUTHORIZED;

    private final InstructionService service = new InstructionService(
            store,
            mock(InstructionFacts.class),
            pricing,
            publications,
            mock(MarketDefinitions.class),
            new Direct(),
            Clock.fixed(NOW, ZoneOffset.UTC),
            new FollowGuard(mock(LockStore.class), follows, mock(FamilyStore.class), new Standings(() -> answer)),
            mock(FamilyExpansion.class, call -> call.getArgument(1)),
            Profiles.anyIsRegistered());

    private static Instruction instruction(Instruction.Type type, long secondsAgo) {
        var change = new MarketChange(
                MARKET,
                1,
                type == Instruction.Type.FOLLOW_SOURCE ? MarketChange.Strategy.REFERENCE : MarketChange.Strategy.MANUAL,
                List.of(new MarketChange.Odds("OUTCOME:OVER", "-110")),
                0L,
                null,
                null,
                "provider",
                NOW.minusSeconds(secondsAgo),
                null,
                null,
                null);
        return Instruction.received(
                UUID.randomUUID(),
                "key",
                PROFILE,
                type,
                "operations",
                "synthetic",
                1L,
                List.of(change),
                NOW.minusSeconds(secondsAgo),
                new Instruction.Publication(EVENT, 1L, List.of(), null));
    }

    private static Instruction priced(Instruction.Type type, long secondsAgo) {
        return instruction(type, secondsAgo).calculated(UUID.randomUUID(), List.of(), NOW.minusSeconds(secondsAgo));
    }

    private void open(Instruction instruction) {
        when(store.unsettled(200)).thenReturn(List.of(new InstructionStore.Open(SCOPE, instruction)));
        when(store.control(any(), any(), any())).thenReturn(new EventControl(instruction.id(), List.of()));
        var source = new FollowRule.Source(FollowRule.Kind.PROVIDER, "synthetic", "main", null, null, null);
        when(follows.rule(SCOPE, PROFILE, EVENT))
                .thenReturn(Optional.of(new FollowRule(
                        PROFILE,
                        EVENT,
                        1,
                        true,
                        source,
                        List.of(),
                        1,
                        "trader",
                        "synthetic",
                        NOW.plusSeconds(600),
                        NOW)));
        when(follows.origin(instruction.id()))
                .thenReturn(Optional.of(new FollowOrigin(PROFILE, EVENT, 1, NOW.minusSeconds(20), null, Map.of())));
        when(store.decide(any(), any(), any())).thenReturn(true);
        when(store.settle(any(), any(), any())).thenReturn(true);
    }

    private void endedAs(Instruction.State state) {
        verify(store)
                .settle(
                        eq(SCOPE),
                        argThat(done -> done.state() == state && "AUTHORITY_WAIT".equals(done.refusalCode())),
                        any());
        verify(store).endedWaiting(eq(SCOPE), any());
    }

    @Test
    void anUnpricedOneWaitsAndEndsAfterSixtySeconds() {
        answer = PersonAuthority.Answer.UNKNOWN;
        open(instruction(Instruction.Type.FOLLOW_SOURCE, 59));

        service.resume();

        verify(pricing, never()).calculate(any(), any());
        verify(store, never()).decide(any(), any(), any());

        open(instruction(Instruction.Type.FOLLOW_SOURCE, 60));
        service.resume();

        verify(store).decide(eq(SCOPE), argThat(done -> "AUTHORITY_WAIT".equals(done.refusalCode())), any());
        verify(pricing, never()).calculate(any(), any());
    }

    @Test
    void aPricedOneThatWasNeverSentIsNeitherSentNorMarkedWhileItWaits() {
        answer = PersonAuthority.Answer.UNKNOWN;
        open(priced(Instruction.Type.FOLLOW_SOURCE, 10));

        service.resume();

        verify(publications, never()).publish(any(), any());
        verify(follows, never()).markSent(any());
        verify(store, never()).settle(any(), any(), any());
    }

    @Test
    void anOldAutomaticPriceIsWithdrawnAndNeverPublishedEvenWhenAuthorityIsBack() {
        var old = priced(Instruction.Type.FOLLOW_SOURCE, 61);
        open(old);
        when(follows.sent(old.id())).thenReturn(true);
        when(publications.withdraw(any(), any())).thenReturn(new Publications.Outcome.Refused("WITHDRAWN"));

        service.resume();

        verify(publications, never()).publish(any(), any());
        endedAs(Instruction.State.FAILED);
    }

    @Test
    void aPriceThatTheFenceKeptOutForSixtySecondsIsTakenBack() {
        open(priced(Instruction.Type.SET_MARKET_PRICES, 60));
        when(publications.publish(any(), any()))
                .thenThrow(new Problem(ErrorKind.UNAVAILABLE, "FENCE_UNCONFIRMED", "synthetic", true));
        when(publications.withdraw(any(), any())).thenReturn(new Publications.Outcome.Refused("WITHDRAWN"));

        service.resume();

        endedAs(Instruction.State.FAILED);
    }

    @Test
    void anyOtherSilenceOfThePublicationOwnerLeavesAPersonsPriceWaiting() {
        open(priced(Instruction.Type.SET_MARKET_PRICES, 600));
        when(publications.publish(any(), any()))
                .thenThrow(new Problem(ErrorKind.UNAVAILABLE, "PUBLICATION_UNAVAILABLE", "synthetic", true));

        service.resume();

        verify(publications, never()).withdraw(any(), any());
        verify(store, never()).settle(any(), any(), any());
    }
}
