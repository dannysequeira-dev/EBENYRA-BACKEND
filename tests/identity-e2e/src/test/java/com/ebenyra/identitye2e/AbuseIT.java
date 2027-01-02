package com.ebenyra.identitye2e;

import static com.ebenyra.identitye2e.IdentityStack.PASSWORD;
import static com.ebenyra.identitye2e.IdentityStack.body;
import static com.ebenyra.identitye2e.IdentityStack.count;
import static com.ebenyra.identitye2e.IdentityStack.email;
import static com.ebenyra.identitye2e.IdentityStack.mail;
import static com.ebenyra.identitye2e.IdentityStack.source;
import static com.ebenyra.identitye2e.IdentityStack.subjectOf;
import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.function.IntFunction;
import org.junit.jupiter.api.Test;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** One-time things under races, committed refusals, equal answers and the limits (A-AUT-13, 14, 15). */
class AbuseIT {

    /** The stated bound of A-AUT-14 for the difference of the medians. */
    private static final long BOUND_MILLIS = 40;

    private static final Logger LOG = LoggerFactory.getLogger(AbuseIT.class);

    private final IdentityStack stack = IdentityStack.shared();

    private static <T> List<T> together(int parties, IntFunction<T> work) throws Exception {
        CyclicBarrier barrier = new CyclicBarrier(parties);
        try (var pool = Executors.newFixedThreadPool(parties)) {
            List<Future<T>> futures = new ArrayList<>();
            for (int i = 0; i < parties; i++) {
                int party = i;
                futures.add(pool.submit(() -> {
                    barrier.await();
                    return work.apply(party);
                }));
            }
            List<T> results = new ArrayList<>();
            for (Future<T> future : futures) {
                results.add(future.get());
            }
            return results;
        }
    }

    @Test
    void parallelUsesOfOneTokenHaveOneWinner() throws Exception {
        var brand = IdentityStack.brand();
        String email = email();
        stack.register(brand, email);
        String verification = mail(email, "VERIFY", 0).token();
        var verified = together(2, i -> stack.verify(brand, verification, PASSWORD));
        assertThat(verified).extracting(IdentityStack.Response::status).containsExactlyInAnyOrder(200, 409);

        stack.post("/recoveries", body("host", brand.host(), "email", email, "source", source()));
        String recovery = mail(email, "RECOVER", 0).token();
        var recovered = together(
                2,
                i -> stack.post(
                        "/recoveries/completions",
                        body("host", brand.host(), "token", recovery, "password", "winner number " + i + " phrase")));
        assertThat(recovered).extracting(IdentityStack.Response::status).containsExactlyInAnyOrder(200, 409);
        // The loser proved nothing: it is counted, not written to the audit.
        assertThat(count("SELECT coalesce(sum(count), 0) FROM refusal_count WHERE reason = 'TOKEN_INVALID'"))
                .isPositive();
    }

    @Test
    void failedAttemptsAreReservedBeforeHashingAndStayAfterTheRefusal() throws Exception {
        var brand = IdentityStack.brand();
        String email = stack.player(brand);
        UUID subject = UUID.fromString(subjectOf(email));
        String source = source();

        var guesses = together(8, i -> stack.signIn(brand, email, "wrong guess number " + i, source, null, null));

        // Five pass to the hashing whatever their order; the reservation of each counted against the next.
        assertThat(guesses).filteredOn(r -> r.code().equals("SIGN_IN_REFUSED")).hasSizeLessThanOrEqualTo(5);
        assertThat(guesses).filteredOn(r -> r.code().equals("TRY_LATER")).hasSizeGreaterThanOrEqualTo(3);
        long refused =
                guesses.stream().filter(r -> r.code().equals("SIGN_IN_REFUSED")).count();
        assertThat(count(
                        "SELECT count(*) FROM auth_audit WHERE target = ? AND operation = 'session.open' "
                                + "AND outcome = 'REFUSED' AND reason_code = 'WRONG_PASSWORD'",
                        subject.toString()))
                .isEqualTo(refused);
        assertThat(count("SELECT coalesce(sum(count), 0) FROM refusal_count WHERE reason = 'DELAYED'"))
                .isPositive();
        // A-AUT-15: the pair is delayed, the owner from another address is not.
        assertThat(stack.signIn(brand, email, PASSWORD, source, null, null).code())
                .isEqualTo("TRY_LATER");
        assertThat(stack.signIn(brand, email, PASSWORD).status()).isEqualTo(200);
    }

    @Test
    void duringAnAttackTheOwnerSignsInFromAKnownBrowserAndOthersGainNothingWithItsCookie() {
        var brand = IdentityStack.brand();
        String email = stack.player(brand);
        String other = stack.player(brand);
        String home = source();
        String device = stack.signIn(brand, email, PASSWORD, home, null, null).text("deviceToken");
        for (int i = 0; i < 24; i++) {
            stack.signIn(brand, email, "attack guess number " + i, source(), null, null);
        }

        long started = System.nanoTime();
        assertThat(stack.signIn(brand, email, PASSWORD, home, device, null).status())
                .isEqualTo(200);
        assertThat(millis(started)).isLessThan(1_000);
        // Without the cookie the owner is slowed, never refused.
        assertThat(stack.signIn(brand, email, PASSWORD).status()).isEqualTo(200);

        String attacker = source();
        for (int i = 0; i < 5; i++) {
            stack.signIn(brand, other, "wrong other number " + i, attacker, null, null);
        }
        assertThat(stack.signIn(brand, other, "wrong other again", attacker, device, null)
                        .code())
                .isEqualTo("TRY_LATER");
        for (int i = 0; i < 10; i++) {
            assertThat(stack.signIn(brand, email, "stolen cookie " + i, attacker, device, null)
                            .code())
                    .isEqualTo("SIGN_IN_REFUSED");
        }
        // The cookie has a limit of its own: after it, it counts for nothing.
        stack.signIn(brand, email, "stolen cookie again", attacker, device, null);
        assertThat(count("SELECT count(*) FROM device WHERE subject_id = ?", UUID.fromString(subjectOf(email))))
                .isLessThanOrEqualTo(5);
    }

    @Test
    void mailIsLimitedPerNameWithoutChangingTheAnswer() {
        var brand = IdentityStack.brand();
        String email = email();
        for (int i = 0; i < 6; i++) {
            assertThat(stack.register(brand, email).status()).isEqualTo(202);
        }
        mail(email, "VERIFY", 2);
        IdentityStack.pause(300);
        assertThat(IdentityStack.MAILBOX.stream().filter(m -> m.recipient().equals(email)))
                .hasSize(3);
    }

    @Test
    void knownAndUnknownNamesAnswerAlikeAndTakeComparableTime() {
        var brand = IdentityStack.brand();
        String known = stack.player(brand);
        List<Long> knownSignIn = new ArrayList<>();
        List<Long> unknownSignIn = new ArrayList<>();
        List<Long> knownRecovery = new ArrayList<>();
        List<Long> unknownRecovery = new ArrayList<>();
        String knownDevice = null;
        for (int i = 0; i < 4; i++) {
            stack.signIn(brand, known, "warm up guess " + i, source(), knownDevice, null);
        }
        for (int i = 0; i < 14; i++) {
            long start = System.nanoTime();
            var one = stack.signIn(brand, known, "a wrong pass phrase", source(), null, null);
            knownSignIn.add(millis(start));
            start = System.nanoTime();
            var two = stack.signIn(brand, email(), "a wrong pass phrase", source(), null, null);
            unknownSignIn.add(millis(start));
            assertThat(one.status()).isEqualTo(two.status()).isEqualTo(403);
            assertThat(one.code()).isEqualTo(two.code());
        }
        for (int i = 0; i < 3; i++) {
            long start = System.nanoTime();
            var one = stack.post("/recoveries", body("host", brand.host(), "email", known, "source", source()));
            knownRecovery.add(millis(start));
            start = System.nanoTime();
            var two = stack.post("/recoveries", body("host", brand.host(), "email", email(), "source", source()));
            unknownRecovery.add(millis(start));
            assertThat(one.body()).isEqualTo(two.body());
        }
        LOG.warn(
                "A-AUT-14 medians ms: sign-in known {} unknown {}; recovery known {} unknown {}",
                median(knownSignIn),
                median(unknownSignIn),
                median(knownRecovery),
                median(unknownRecovery));
        assertThat(Math.abs(median(knownSignIn) - median(unknownSignIn))).isLessThan(BOUND_MILLIS);
        assertThat(Math.abs(median(knownRecovery) - median(unknownRecovery))).isLessThan(BOUND_MILLIS);
    }

    private static long millis(long start) {
        return (System.nanoTime() - start) / 1_000_000;
    }

    private static long median(List<Long> values) {
        List<Long> sorted = values.stream().sorted().toList();
        return sorted.get(sorted.size() / 2);
    }
}
