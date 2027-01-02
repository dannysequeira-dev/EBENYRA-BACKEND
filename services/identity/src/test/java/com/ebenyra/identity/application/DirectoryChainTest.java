package com.ebenyra.identity.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.ebenyra.common.domain.exceptions.Problem;
import com.ebenyra.identity.application.port.DirectorySource;
import com.ebenyra.identity.domain.Canonical;
import java.time.Clock;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;

/** The chain of the directory is verified; another history denies every book and is never accepted again (F012-06). */
class DirectoryChainTest {

    private static final UUID RECORD = UUID.randomUUID();
    private static final Map<String, String> FIELDS = Map.of("state", "ACTIVE");

    private final AtomicReference<DirectorySource.Page> next = new AtomicReference<>();
    private final Directory directory = new Directory(
            (epoch, after, until) -> next.get(), Clock.systemUTC(), System::nanoTime, Duration.ofSeconds(5));

    private static String digest(long epoch) {
        return Canonical.chain(Canonical.origin(epoch), epoch, 1, "BOOK", RECORD.toString(), FIELDS);
    }

    private static DirectorySource.Page first(long epoch, String digest) {
        var change = new DirectorySource.Change(1, "BOOK", RECORD, FIELDS, digest);
        return new DirectorySource.Page(epoch, List.of(change), 1, 1, Canonical.origin(epoch), digest);
    }

    @Test
    void aVerifiedChainIsUsedUntilAnotherHistoryAppears() {
        next.set(first(1, digest(1)));
        directory.refresh();
        assertThat(directory.differs()).isFalse();
        assertThat(directory.resolve("nobody.synthetic.test")).isEmpty();

        next.set(new DirectorySource.Page(1, List.of(), 1, 1, "another history", "another history"));
        directory.refresh();
        assertThat(directory.differs()).isTrue();
        assertThatThrownBy(() -> directory.resolve("nobody.synthetic.test")).isInstanceOf(Problem.class);

        next.set(new DirectorySource.Page(1, List.of(), 1, 1, digest(1), digest(1)));
        directory.refresh();
        assertThat(directory.ageSeconds()).isEqualTo(-1);
    }

    @Test
    void aRecordThatDoesNotMatchItsDigestIsNotUsed() {
        next.set(first(1, "0".repeat(64)));
        directory.refresh();

        assertThat(directory.differs()).isTrue();
        assertThatThrownBy(() -> directory.resolve("nobody.synthetic.test")).isInstanceOf(Problem.class);
    }
}
