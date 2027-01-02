package com.ebenyra.tradingoperations.application;

import static org.assertj.core.api.Assertions.assertThat;

import com.ebenyra.common.domain.valueobjects.Scope;
import com.ebenyra.tradingoperations.application.port.PersonAuthority;
import com.ebenyra.tradingoperations.application.port.ResponsibilityStore;
import com.ebenyra.tradingoperations.domain.Work;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.Test;

/** How long an answer holds, whom it is about, and what a denial leaves behind. */
class ResponsibilityTest {

    private static final Scope SCOPE = new Scope(UUID.randomUUID(), UUID.randomUUID());
    private static final Work WORK = Work.rule(UUID.randomUUID(), UUID.randomUUID(), 1);
    private static final List<Scope> IN = List.of(SCOPE);

    private final List<ResponsibilityStore.Entry> entries = new ArrayList<>();
    private final AtomicLong nanos = new AtomicLong();
    private PersonAuthority.Answer answer = PersonAuthority.Answer.AUTHORIZED;
    private Runnable whileAsked = () -> {};

    private final ResponsibilityStore store = new ResponsibilityStore() {
        @Override
        public Optional<Entry> latest(Scope scope, Work work) {
            return entries.isEmpty() ? Optional.empty() : Optional.of(entries.getLast());
        }

        @Override
        public boolean claim(Scope scope, Work work, Entry entry) {
            return entry.sequence() == entries.size() + 1 && entries.add(entry);
        }
    };

    private Responsibility responsibility(boolean authorsWithoutPerson) {
        return new Responsibility(
                store,
                (scope, person) -> {
                    whileAsked.run();
                    return answer;
                },
                new Direct(),
                Clock.fixed(Instant.EPOCH, ZoneOffset.UTC),
                nanos::get,
                (author, in) -> "operations".equals(author),
                authorsWithoutPerson);
    }

    private void heldBy(String person) {
        entries.add(new ResponsibilityStore.Entry(
                entries.size() + 1, person, UUID.randomUUID(), null, null, "synthetic", Instant.EPOCH));
    }

    private void pass(long seconds) {
        nanos.addAndGet(Duration.ofSeconds(seconds).toNanos());
    }

    @Test
    void anAnswerHoldsTenSecondsFromWhenItWasAskedFor() {
        heldBy("person-a");
        var responsibility = responsibility(true);
        whileAsked = () -> pass(4);
        responsibility.ask(SCOPE, WORK, IN);

        pass(6);
        assertThat(responsibility.verdict(SCOPE, WORK, "x", IN)).isEqualTo(PersonAuthority.Answer.AUTHORIZED);
        pass(1);
        assertThat(responsibility.verdict(SCOPE, WORK, "x", IN)).isEqualTo(PersonAuthority.Answer.UNKNOWN);
    }

    @Test
    void anAnswerAboutTheFormerPersonSaysNothingAboutTheNewOne() {
        heldBy("person-a");
        var responsibility = responsibility(true);
        answer = PersonAuthority.Answer.DENIED;
        // Somebody takes over while the former person is asked about.
        whileAsked = () -> heldBy("person-b");

        responsibility.ask(SCOPE, WORK, IN);

        assertThat(entries).extracting(ResponsibilityStore.Entry::person).containsExactly("person-a", "person-b");
        assertThat(responsibility.verdict(SCOPE, WORK, "x", IN)).isEqualTo(PersonAuthority.Answer.UNKNOWN);
    }

    @Test
    void aDenialWaitsForTakeover() {
        heldBy("person-a");
        var responsibility = responsibility(true);
        answer = PersonAuthority.Answer.DENIED;

        responsibility.ask(SCOPE, WORK, IN);

        assertThat(entries.getLast().cause()).isEqualTo("AUTHORITY_DENIED");
        assertThat(responsibility.verdict(SCOPE, WORK, "x", IN)).isEqualTo(PersonAuthority.Answer.DENIED);
    }

    @Test
    void silenceEndsNothingAndIsMeasured() {
        heldBy("person-a");
        var responsibility = responsibility(true);
        answer = PersonAuthority.Answer.UNKNOWN;

        responsibility.ask(SCOPE, WORK, IN);
        pass(30);
        responsibility.ask(SCOPE, WORK, IN);
        pass(1);

        assertThat(entries).hasSize(1);
        assertThat(responsibility.unknownFor()).isEqualTo(Duration.ofSeconds(31));
    }

    @Test
    void workWithoutAPersonKeepsTheCheckOfItsAuthorUntilTheWindowEnds() {
        var during = responsibility(true);
        during.ask(SCOPE, WORK, IN);
        assertThat(during.verdict(SCOPE, WORK, "operations", IN)).isEqualTo(PersonAuthority.Answer.AUTHORIZED);

        var after = responsibility(false);
        after.ask(SCOPE, WORK, IN);
        assertThat(after.verdict(SCOPE, WORK, "operations", IN)).isEqualTo(PersonAuthority.Answer.DENIED);
        assertThat(entries.getLast().cause()).isEqualTo("NO_RESPONSIBLE_PERSON");
    }
}
