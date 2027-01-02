package com.ebenyra.identitye2e;

import static com.ebenyra.identitye2e.IdentityStack.reply;
import static com.ebenyra.identitye2e.IdentityStack.serve;

import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.crypto.MACSigner;
import com.nimbusds.jose.crypto.RSASSASigner;
import com.nimbusds.jose.jwk.JWKSet;
import com.nimbusds.jose.jwk.RSAKey;
import com.nimbusds.jose.jwk.gen.RSAKeyGenerator;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.URI;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Base64;
import java.util.Date;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Consumer;
import tools.jackson.databind.json.JsonMapper;

/** A synthetic OpenID provider with its own keys. It exists in the tests only and in no image. */
final class StubProvider {

    static final String CLIENT = "synthetic-client";
    static final String SECRET = "synthetic-client-value";

    /** What the next token of a code says, and how it is signed. */
    static final class Token {
        final Map<String, Object> claims = new HashMap<>();
        boolean foreignKey;
        boolean hmac;
    }

    private record Grant(String challenge, String redirectUri, Token token) {}

    private final HttpServer server;
    private final Map<String, Grant> grants = new ConcurrentHashMap<>();
    private volatile RSAKey key = newKey();
    volatile boolean down;
    volatile long delayMillis;

    StubProvider() {
        server = serve(this::answer);
    }

    String issuer() {
        return "http://127.0.0.1:" + server.getAddress().getPort();
    }

    void rotateKey() {
        key = newKey();
    }

    static Map<String, String> query(String url) {
        return form(URI.create(url).getRawQuery());
    }

    /** What the browser does at the provider: the person signs in there and comes back with a code. */
    String authorize(String authorizationUrl, String account, String email, Consumer<Token> change) {
        Map<String, String> asked = query(authorizationUrl);
        if (!"S256".equals(asked.get("code_challenge_method"))
                || !"code".equals(asked.get("response_type"))
                || !CLIENT.equals(asked.get("client_id"))) {
            throw new AssertionError("Not the expected request: " + asked);
        }
        Token token = new Token();
        long now = System.currentTimeMillis() / 1000;
        token.claims.put("iss", issuer());
        token.claims.put("sub", account);
        token.claims.put("aud", CLIENT);
        token.claims.put("azp", CLIENT);
        token.claims.put("exp", now + 300);
        token.claims.put("iat", now);
        token.claims.put("nonce", asked.get("nonce"));
        token.claims.put("email", email);
        token.claims.put("email_verified", true);
        change.accept(token);
        String code = UUID.randomUUID().toString();
        grants.put(code, new Grant(asked.get("code_challenge"), asked.get("redirect_uri"), token));
        return code;
    }

    private static RSAKey newKey() {
        try {
            return new RSAKeyGenerator(2048).keyID(UUID.randomUUID().toString()).generate();
        } catch (Exception impossible) {
            throw new IllegalStateException(impossible);
        }
    }

    private static Map<String, String> form(String text) {
        Map<String, String> values = new HashMap<>();
        for (String pair : text.split("&")) {
            String[] parts = pair.split("=", 2);
            values.put(parts[0], URLDecoder.decode(parts[1], StandardCharsets.UTF_8));
        }
        return values;
    }

    private void answer(HttpExchange exchange) throws IOException {
        try {
            if (down) {
                reply(exchange, 503, "{}");
                return;
            }
            JsonMapper json = new JsonMapper();
            switch (exchange.getRequestURI().getPath()) {
                case "/.well-known/openid-configuration" ->
                    reply(
                            exchange,
                            200,
                            json.writeValueAsString(Map.of(
                                    "issuer", issuer(),
                                    "authorization_endpoint", issuer() + "/authorize",
                                    "token_endpoint", issuer() + "/token",
                                    "jwks_uri", issuer() + "/keys")));
                case "/keys" -> reply(exchange, 200, new JWKSet(List.of(key.toPublicJWK())).toString());
                case "/token" -> {
                    IdentityStack.pause(delayMillis);
                    Map<String, String> sent =
                            form(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
                    Grant grant = grants.remove(sent.get("code"));
                    String verifier = sent.getOrDefault("code_verifier", "");
                    String challenge = Base64.getUrlEncoder()
                            .withoutPadding()
                            .encodeToString(MessageDigest.getInstance("SHA-256")
                                    .digest(verifier.getBytes(StandardCharsets.US_ASCII)));
                    if (grant == null
                            || !grant.challenge().equals(challenge)
                            || !grant.redirectUri().equals(sent.get("redirect_uri"))) {
                        reply(exchange, 400, "{\"error\":\"invalid_grant\"}");
                        return;
                    }
                    reply(
                            exchange,
                            200,
                            json.writeValueAsString(Map.of(
                                    "access_token",
                                    "synthetic-access",
                                    "token_type",
                                    "Bearer",
                                    "expires_in",
                                    300,
                                    "id_token",
                                    sign(grant.token()))));
                }
                default -> reply(exchange, 404, "{}");
            }
        } catch (IOException failed) {
            throw failed;
        } catch (Exception failed) {
            throw new IllegalStateException(failed);
        }
    }

    private String sign(Token token) throws Exception {
        JWTClaimsSet.Builder claims = new JWTClaimsSet.Builder();
        token.claims.forEach((name, value) -> claims.claim(
                name,
                value instanceof Long seconds && (name.equals("exp") || name.equals("iat"))
                        ? new Date(seconds * 1000)
                        : value));
        if (token.hmac) {
            SignedJWT jwt = new SignedJWT(new JWSHeader(JWSAlgorithm.HS256), claims.build());
            jwt.sign(new MACSigner("x".repeat(64)));
            return jwt.serialize();
        }
        RSAKey signing = token.foreignKey ? newKey() : key;
        SignedJWT jwt = new SignedJWT(
                new JWSHeader.Builder(JWSAlgorithm.RS256).keyID(key.getKeyID()).build(), claims.build());
        jwt.sign(new RSASSASigner(signing));
        return jwt.serialize();
    }
}
