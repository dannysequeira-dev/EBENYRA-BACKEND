package com.ebenyra.infrastructure.delegatedcontext;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.nimbusds.jose.JOSEException;
import com.nimbusds.jose.JOSEObjectType;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.JWSObject;
import com.nimbusds.jose.Payload;
import com.nimbusds.jose.crypto.MACSigner;
import com.nimbusds.jose.util.Base64URL;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

/** A-MCH-04 and F012-01: each fault alone is refused, on a context that is otherwise accepted. */
class ContextVerifierTest {

    private static final RequestBinding BINDING = new RequestBinding("s13.instruction.give", "key-1", "0".repeat(64));

    private final Signing s02 = new Signing();

    private Map<String, Object> claims(RequestBinding binding) {
        return new LinkedHashMap<>(Signing.context(binding).claims());
    }

    @Test
    void acceptsAReadAndABoundChange() {
        ContextVerifier verifier = s02.verifier();
        DelegatedContext read = Signing.context(null);

        assertThat(verifier.verify(s02.sign(read.claims()), "api-gateway", null))
                .isEqualTo(read);
        DelegatedContext change = Signing.context(BINDING);
        assertThat(verifier.verify(s02.sign(change.claims()), "api-gateway", BINDING))
                .isEqualTo(change);
        // Compatibility: an unknown optional claim is ignored.
        Map<String, Object> more = claims(null);
        more.put("somethingNew", "x");
        assertThat(verifier.verify(s02.sign(more), "api-gateway", null).audience())
                .isEqualTo("trading-operations");
    }

    static Stream<Arguments> claimFaults() {
        long now = Signing.S02_TIME.getEpochSecond();
        return Stream.of(
                fault("VERSION", claims -> claims.put("ver", 2)),
                fault("ISSUER", claims -> claims.put("iss", "someone-else")),
                fault("AUDIENCE", claims -> claims.put("aud", "market-publication")),
                fault("CLAIM_aud", claims -> claims.put("aud", List.of("trading-operations", "x"))),
                fault("PRESENTER", claims -> claims.put("presenter", "trading-operations")),
                fault("TIME", claims -> {
                    claims.put("iat", now + 3);
                    claims.put("exp", now + 20);
                }),
                // The clock of the verifier is at exp: no tolerance.
                fault("TIME", claims -> {
                    claims.put("iat", now - 30);
                    claims.put("exp", now);
                }),
                fault("TIME", claims -> claims.put("exp", now + 31)),
                fault("TIME", claims -> claims.put("exp", now)),
                fault("EPOCH", claims -> claims.put("epoch", 4)),
                fault("EPOCH", claims -> claims.put("epoch", 9_000_000_000L)),
                fault(
                        "SCOPE",
                        claims -> claims.put(
                                "scope",
                                Map.of("kind", "TENANT", "tenantId", Signing.TENANT.toString(), "bookId", "x"))),
                fault("SCOPE", claims -> claims.put("scope", Map.of("kind", "GLOBAL"))),
                fault("PERMISSIONS", claims -> claims.put("permissions", List.of())),
                fault("PERMISSIONS", claims -> claims.put("permissions", List.of("trading:read", "trading:read"))),
                fault("PERMISSIONS", claims -> claims.put("permissions", List.of("*"))),
                fault("PERSON_CLAIMS", claims -> claims.remove("sid")),
                fault("PERSON_CLAIMS", claims -> claims.remove("assurance")),
                fault("ANONYMOUS_CLAIMS", claims -> claims.put("principalKind", "ANONYMOUS")),
                fault("CLASS", claims -> {
                    claims.put("class", "MUTATE");
                    claims.put("operation", "s13.instruction.give");
                    claims.put("operationKey", "key-1");
                    claims.put("requestHash", "0".repeat(64));
                    claims.put("exp", now + 10);
                }),
                fault("CLAIM_decisionId", claims -> claims.remove("decisionId")),
                fault("CLAIM_grantVersion", claims -> claims.put("grantVersion", "4")));
    }

    private static Arguments fault(String reason, Consumer<Map<String, Object>> change) {
        return Arguments.of(reason, change);
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("claimFaults")
    void refusesEachFaultyClaim(String reason, Consumer<Map<String, Object>> change) {
        Map<String, Object> claims = claims(null);
        change.accept(claims);

        refused(s02.sign(claims), null, reason);
    }

    @Test
    void refusesEveryOtherHeaderKeyAndForm() throws JOSEException {
        Map<String, Object> claims = claims(null);
        refused(Signing.sign(Signing.header().build(), claims, Signing.key("k1")), null, "SIGNATURE");
        refused(Signing.sign(Signing.header().keyID("k9").build(), claims, s02.key), null, "KEY");
        refused(Signing.sign(Signing.header().type(JOSEObjectType.JWT).build(), claims, s02.key), null, "TYPE");
        refused(Signing.sign(Signing.header().type(null).build(), claims, s02.key), null, "TYPE");
        refused(
                Signing.sign(
                        Signing.header()
                                .type(new JOSEObjectType("EBENYRA-CONTEXT+JWT"))
                                .build(),
                        claims,
                        s02.key),
                null,
                "TYPE");
        refused(
                Signing.sign(
                        Signing.header()
                                .criticalParams(java.util.Set.of("x"))
                                .customParam("x", "y")
                                .build(),
                        claims,
                        s02.key),
                null,
                "HEADER");
        JWSObject mac = new JWSObject(
                new JWSHeader.Builder(JWSAlgorithm.HS256)
                        .type(new JOSEObjectType(DelegatedContext.TYPE))
                        .keyID("k1")
                        .build(),
                new Payload(claims));
        mac.sign(new MACSigner(new byte[32]));
        refused(mac.serialize(), null, "ALGORITHM");
        String unsigned = Base64URL.encode("{\"alg\":\"none\",\"typ\":\"ebenyra-context+jwt\"}") + "."
                + new Payload(claims).toBase64URL() + ".";
        refused(unsigned, null, "MALFORMED");
        refused("not-a-context", null, "MALFORMED");
        refused(null, null, "SIZE");
        claims.put("filler", "x".repeat(DelegatedContext.MAX_BYTES));
        refused(s02.sign(claims), null, "SIZE");
    }

    @Test
    void refusesAnotherOperationKeyOrRequestAndAReadOnAChange() {
        String change = s02.sign(claims(BINDING));

        refused(change, new RequestBinding("s13.rule.stop", "key-1", "0".repeat(64)), "BINDING");
        refused(change, new RequestBinding("s13.instruction.give", "key-2", "0".repeat(64)), "BINDING");
        refused(change, new RequestBinding("s13.instruction.give", "key-1", "1".repeat(64)), "BINDING");
        refused(change, null, "CLASS");
        refused(s02.sign(claims(null)), BINDING, "CLASS");
        Map<String, Object> unbound = claims(BINDING);
        unbound.remove("requestHash");
        refused(s02.sign(unbound), BINDING, "CLAIM_requestHash");
        Map<String, Object> longer = claims(BINDING);
        longer.put("exp", Signing.S02_TIME.getEpochSecond() + 11);
        refused(s02.sign(longer), BINDING, "TIME");
    }

    @Test
    void judgesByTheTimeOfS02AndStopsAtExpiry() {
        ContextVerifier verifier = s02.verifier();
        String context = s02.sign(claims(null));

        s02.advance(Duration.ofSeconds(29));
        assertThat(verifier.verify(context, "api-gateway", null)).isNotNull();
        s02.advance(Duration.ofSeconds(1));
        assertThatThrownBy(() -> verifier.verify(context, "api-gateway", null)).hasMessage("TIME");
    }

    @Test
    void refusesBelowTheEpochFloorAndWithoutAGoodMeasurement() {
        String context = s02.sign(claims(null));
        ContextVerifier below = new ContextVerifier(s02.keys(4, new RemoteClock(s02.nanos::get)), "trading-operations");
        assertThatThrownBy(() -> below.verify(context, "api-gateway", null)).hasMessage("EPOCH_BELOW_FLOOR");

        s02.roundTrip = Duration.ofMillis(4001).toNanos();
        ContextVerifier slow = s02.verifier();
        assertThatThrownBy(() -> slow.verify(context, "api-gateway", null)).hasMessage("CLOCK");
    }

    private void refused(String context, RequestBinding expected, String reason) {
        ContextVerifier verifier = s02.verifier();
        assertThatThrownBy(() -> verifier.verify(context, "api-gateway", expected))
                .isInstanceOf(ContextRefused.class)
                .hasMessage(reason);
    }
}
