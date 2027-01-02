package com.ebenyra.identitye2e;

import static com.ebenyra.identitye2e.IdentityStack.CLOCK;
import static com.ebenyra.identitye2e.IdentityStack.PASSWORD;
import static com.ebenyra.identitye2e.IdentityStack.body;
import static org.assertj.core.api.Assertions.assertThat;

import com.ebenyra.identity.adapter.out.crypto.Rfc6238Codes;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.function.IntFunction;

/** A player with a second factor, as an authenticator application holds it. */
record Factor(IdentityStack.Brand brand, String email, byte[] secret, String handle, List<String> recovery) {

    static Factor enrol(IdentityStack stack, IdentityStack.Brand brand) {
        String email = stack.player(brand);
        return enrol(stack, brand, email, stack.session(brand, email));
    }

    static Factor enrol(IdentityStack stack, IdentityStack.Brand brand, String email, String session) {
        var enrolment = stack.post("/factors/totp", body("handle", session, "host", brand.host()));
        assertThat(enrolment.status()).as(enrolment.body().toString()).isEqualTo(200);
        byte[] secret = decode(enrolment.text("secret"));
        var confirmed = stack.post(
                "/factors/totp/confirmation", body("handle", session, "host", brand.host(), "code", code(secret)));
        assertThat(confirmed.status()).as(confirmed.body().toString()).isEqualTo(200);
        List<String> recovery = new ArrayList<>();
        confirmed.body().path("recoveryCodes").forEach(value -> recovery.add(value.asString("")));
        return new Factor(brand, email, secret, confirmed.text("handle"), recovery);
    }

    /** The code of the current step; moves the clock first, since a step is used once. */
    String next() {
        CLOCK.advance(Duration.ofSeconds(60));
        IdentityStack.awaitDirectory();
        return code(secret);
    }

    static String code(byte[] secret) {
        return Rfc6238Codes.code(secret, CLOCK.instant().getEpochSecond() / 30, 6);
    }

    /** A code that is not right for any step near now. */
    String wrong() {
        long step = CLOCK.instant().getEpochSecond() / 30;
        for (int candidate = 0; ; candidate++) {
            String text = String.format("%06d", candidate);
            boolean near = false;
            for (long at = step - 3; at <= step + 3; at++) {
                near |= Rfc6238Codes.code(secret, at, 6).equals(text);
            }
            if (!near) {
                return text;
            }
        }
    }

    String challenge(IdentityStack stack) {
        var first = stack.signIn(brand, email, PASSWORD);
        assertThat(first.text("status")).as(first.body().toString()).isEqualTo("FACTOR_REQUIRED");
        return first.text("challenge");
    }

    IdentityStack.Response complete(IdentityStack stack, String challenge, String code, String device) {
        return stack.post(
                "/sessions/factor",
                body("host", brand.host(), "challenge", challenge, "code", code, "deviceToken", device));
    }

    static <T> List<T> together(int parties, IntFunction<T> work) throws Exception {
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

    private static byte[] decode(String text) {
        byte[] bytes = new byte[text.length() * 5 / 8];
        int buffer = 0;
        int bits = 0;
        int at = 0;
        for (char letter : text.toCharArray()) {
            buffer = (buffer << 5) | "ABCDEFGHIJKLMNOPQRSTUVWXYZ234567".indexOf(letter);
            bits += 5;
            if (bits >= 8) {
                bits -= 8;
                bytes[at++] = (byte) (buffer >>> bits);
            }
        }
        return bytes;
    }
}
