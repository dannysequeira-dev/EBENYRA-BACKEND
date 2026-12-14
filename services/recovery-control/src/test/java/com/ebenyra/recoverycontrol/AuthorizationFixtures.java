package com.ebenyra.recoverycontrol;

import com.ebenyra.common.domain.identity.Digests;
import com.ebenyra.common.recoverytrust.CanonicalStatement;
import com.ebenyra.recoverycontrol.TrustFixtures.Block;
import com.ebenyra.recoverycontrol.TrustFixtures.Signer;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import tools.jackson.databind.JsonNode;

/**
 * Writes and signs approvals and revocations as the holders of the keys would, outside the system.
 * No production code signs either, and every key lives only for the run.
 */
final class AuthorizationFixtures {

    private AuthorizationFixtures() {}

    static String nonce() {
        return Digests.sha256Hex(UUID.randomUUID().toString()).substring(0, 32);
    }

    static String second(Instant time) {
        return time.truncatedTo(ChronoUnit.SECONDS).toString();
    }

    /** A statement in the making: its fields in order, any of which a test may change. */
    record Draft(String type, Map<String, String> fields) {

        Draft with(String name, String value) {
            if (!fields.containsKey(name)) {
                throw new IllegalArgumentException(name);
            }
            Map<String, String> changed = new LinkedHashMap<>(fields);
            changed.put(name, value);
            return new Draft(type, changed);
        }

        String get(String name) {
            return fields.get(name);
        }

        byte[] bytes() {
            List<CanonicalStatement.Field> list = new ArrayList<>();
            fields.forEach((name, value) -> list.add(new CanonicalStatement.Field(name, value)));
            return new CanonicalStatement(type, list).bytes();
        }

        String digest() {
            return Digests.sha256Hex(bytes());
        }

        Map<String, String> signedBy(Signer signer) {
            return signed(signer.sign(bytes()));
        }

        Map<String, String> signed(String signature) {
            return Map.of("statement", ControlHarness.base64(bytes()), "signature", signature);
        }
    }

    /** What an authority writes after reading the binding of an incident, valid for one hour. */
    static Draft approval(JsonNode binding, Block authority, Instant now) {
        Map<String, String> fields = new LinkedHashMap<>();
        fields.put("environment", binding.get("environment").asString());
        fields.put("deployment", binding.get("deployment").asString());
        fields.put("action", "REOPEN");
        fields.put("incident", binding.get("incidentId").asString());
        fields.put("epoch", binding.get("epoch").asString());
        fields.put("checkpoint-sequence", binding.get("checkpointSequence").asString());
        fields.put("checkpoint-digest", binding.get("checkpointDigest").asString());
        fields.put("evidence-digest", binding.get("evidenceDigest").asString());
        fields.put("control-head", binding.get("controlHead").asString());
        fields.put("role", authority.role());
        fields.put("principal", authority.principal());
        fields.put("subject", authority.subject());
        fields.put("key-id", authority.keyId());
        fields.put("key-version", authority.keyVersion());
        fields.put("trust-version", binding.get("trustVersion").asString());
        fields.put("nonce", nonce());
        fields.put("issued-at", second(now));
        fields.put("expires-at", second(now.plusSeconds(3600)));
        return new Draft("ebenyra-recovery-approval/1", fields);
    }

    static Draft revocation(Block key, String reason, Instant now) {
        Map<String, String> fields = new LinkedHashMap<>();
        fields.put("environment", TrustFixtures.ENVIRONMENT);
        fields.put("deployment", TrustFixtures.DEPLOYMENT);
        fields.put("key-id", key.keyId());
        fields.put("key-version", key.keyVersion());
        fields.put("reason", reason);
        fields.put("effective-at", second(now));
        fields.put("nonce", nonce());
        return new Draft("ebenyra-recovery-revocation/1", fields);
    }
}
