package com.ebenyra.marketpublication.application;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.ebenyra.common.application.ports.UnitOfWork;
import com.ebenyra.marketpublication.application.port.BoardFacts;
import com.ebenyra.marketpublication.application.port.BoardStore;
import com.ebenyra.marketpublication.application.port.Fixtures;
import java.time.Clock;
import java.time.Duration;
import java.util.List;
import java.util.UUID;
import java.util.function.Supplier;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.mockito.invocation.InvocationOnMock;

/** Lowering the authority of one event in many books does not have to fit one bounded transaction. */
class AuthorityDistrustTest {

    @Test
    void eachBookIsLoweredByItselfAndOneThatFailsHoldsNoOther() {
        var store = mock(BoardStore.class);
        var transaction = mock(UnitOfWork.class, AuthorityDistrustTest::run);
        UUID tenant = UUID.randomUUID();
        UUID event = UUID.randomUUID();
        List<UUID> books = Stream.generate(UUID::randomUUID).limit(200).toList();
        when(store.books(tenant, event)).thenReturn(books);
        when(store.lock(any(), any())).thenThrow(new IllegalStateException("synthetic"));
        var authority = new AuthorityService(
                store,
                mock(BoardFacts.class),
                mock(Fixtures.class),
                transaction,
                Clock.systemUTC(),
                Duration.ofSeconds(60));

        assertThatThrownBy(() -> authority.distrustEvent(tenant, event)).isInstanceOf(IllegalStateException.class);

        verify(store, times(200)).lock(any(), any());
        // One statement for the event itself and one in each book's own transaction.
        verify(store, times(201)).ownerStated(any(), any(), anyInt());
    }

    private static Object run(InvocationOnMock call) {
        Object work = call.getArgument(0);
        if (work instanceof Runnable action) {
            action.run();
            return null;
        }
        return ((Supplier<?>) work).get();
    }
}
