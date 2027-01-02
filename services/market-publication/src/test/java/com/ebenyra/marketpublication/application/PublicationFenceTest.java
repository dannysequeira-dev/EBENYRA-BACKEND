package com.ebenyra.marketpublication.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.ebenyra.common.application.ports.AdmissionMode;
import com.ebenyra.common.application.ports.AdmittedContext;
import com.ebenyra.common.application.ports.UnitOfWork;
import com.ebenyra.common.domain.exceptions.Problem;
import com.ebenyra.common.domain.valueobjects.Scope;
import com.ebenyra.marketpublication.application.port.FenceSource;
import com.ebenyra.marketpublication.application.port.FenceStore;
import com.ebenyra.marketpublication.domain.Fence;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Function;
import java.util.function.Supplier;
import org.junit.jupiter.api.Test;

/** F012-02 against an owner that answers from memory and a monotonic clock that the test moves. */
class PublicationFenceTest {

    private static final Scope BOOK = new Scope(UUID.randomUUID(), UUID.randomUUID());
    private static final Scope OTHER = new Scope(UUID.randomUUID(), UUID.randomUUID());

    private final AtomicLong nanos = new AtomicLong(-5_000_000_000L);
    private final Map<Scope, Fence> rows = new HashMap<>();
    private final List<Integer> pages = new ArrayList<>();
    private long epoch = 1;
    private long version = 1;
    private boolean open = true;
    private boolean down;
    private Duration roundTrip = Duration.ZERO;

    private final FenceStore store = new FenceStore() {
        @Override
        public Optional<Fence> find(Scope scope) {
            return Optional.ofNullable(rows.get(scope));
        }

        @Override
        public Optional<Fence> lock(Scope scope) {
            return find(scope);
        }

        @Override
        public void save(Scope scope, Fence fence) {
            rows.put(scope, fence);
        }
    };

    private final FenceSource source = books -> {
        pages.add(books.size());
        if (down) {
            throw new IllegalStateException("down");
        }
        pass(roundTrip);
        return new FenceSource.Answer(
                epoch,
                books.stream()
                        .map(book -> new FenceSource.Stated(book, version, open))
                        .toList());
    };

    private PublicationFence fence = fence(List.of(BOOK), 1);

    private PublicationFence fence(List<Scope> books, long floor) {
        return new PublicationFence(
                new PublicationFence.Settings(true, books, Set.of(OTHER), floor),
                store,
                source,
                new Direct(),
                nanos::get);
    }

    private void pass(Duration time) {
        nanos.addAndGet(time.toNanos());
    }

    private void admitted() {
        fence.requireOpen(BOOK);
    }

    private void refused(String code) {
        assertThatThrownBy(this::admitted)
                .isInstanceOfSatisfying(
                        Problem.class, problem -> assertThat(problem.code()).isEqualTo(code));
    }

    @Test
    void nothingIsAdmittedBeforeTheFirstAnswerAlsoAfterARestart() {
        refused("FENCE_UNCONFIRMED");
        fence.pull();
        admitted();
        // The row is kept, the confirmation is not.
        fence = fence(List.of(BOOK), 1);
        refused("FENCE_UNCONFIRMED");
        down = true;
        assertThatThrownBy(fence::pull).isInstanceOf(IllegalStateException.class);
        refused("FENCE_UNCONFIRMED");
    }

    @Test
    void aShortOutageIsBoundedByTenSecondsFromTheSendingOfTheLastAnsweredQuestion() {
        roundTrip = Duration.ofSeconds(2);
        fence.pull();
        down = true;
        pass(Duration.ofSeconds(8));
        admitted();
        pass(Duration.ofNanos(1));
        refused("FENCE_UNCONFIRMED");
        down = false;
        roundTrip = Duration.ZERO;
        fence.pull();
        admitted();
    }

    @Test
    void aBlockedBookIsRefusedForGoodAndALateOlderAnswerDoesNotLiftIt() {
        version = 2;
        open = false;
        fence.pull();
        refused("BOOK_BLOCKED");
        pass(Duration.ofSeconds(11));
        version = 1;
        open = true;
        fence.pull();
        // The older answer confirms nothing.
        refused("FENCE_UNCONFIRMED");
        assertThat(rows.get(BOOK)).isEqualTo(new Fence(1, 2, false));
        version = 3;
        fence.pull();
        admitted();
    }

    @Test
    void anAnswerOfAnEarlierEpochThanTheFloorIsIgnoredAndALaterEpochStartsAgain() {
        fence = fence(List.of(BOOK), 2);
        fence.pull();
        refused("FENCE_UNCONFIRMED");
        epoch = 2;
        version = 9;
        open = false;
        fence.pull();
        refused("BOOK_BLOCKED");
        epoch = 3;
        version = 1;
        open = true;
        fence.pull();
        admitted();
    }

    @Test
    void aBookThatIsNotNamedFailsClosedAndAnExemptOneIsNotAsked() {
        fence = fence(List.of(new Scope(UUID.randomUUID(), UUID.randomUUID())), 1);
        fence.pull();
        refused("FENCE_UNCONFIRMED");
        fence.requireOpen(OTHER);
    }

    @Test
    void anEnabledFenceWithoutBooksOrWithAnExemptAmongThemDoesNotStart() {
        assertThatThrownBy(() -> fence(List.of(), 1)).isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> fence(List.of(BOOK, OTHER), 1)).isInstanceOf(IllegalStateException.class);
    }

    @Test
    void theBooksAreAskedInPages() {
        List<Scope> books = new ArrayList<>();
        for (int i = 0; i < 250; i++) {
            books.add(new Scope(UUID.randomUUID(), UUID.randomUUID()));
        }
        fence(books, 1).pull();
        assertThat(pages).containsExactly(50, 50, 50, 50, 50);
    }

    private static final class Direct implements UnitOfWork {
        @Override
        public <T> T required(Function<Transaction, T> work) {
            return work.apply(() -> {});
        }

        @Override
        public <T> T admitted(AdmissionMode mode, Function<Transaction, T> work) {
            throw new IllegalStateException("No recovery fence here");
        }

        @Override
        public <T> T admittedWith(AdmissionMode mode, Function<AdmittedContext, T> work) {
            throw new IllegalStateException("No recovery fence here");
        }

        @Override
        public <T> T readOnly(Supplier<T> work) {
            return work.get();
        }

        @Override
        public <T> T snapshot(Supplier<T> work) {
            return work.get();
        }
    }
}
