import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.GeneralSecurityException;
import java.security.KeyFactory;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.MessageDigest;
import java.security.PrivateKey;
import java.security.Signature;
import java.security.spec.PKCS8EncodedKeySpec;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Sandbox only. Opens a deployment of the synthetic sandbox through the real recovery control plane:
 * it generates every key when it runs, never writes one anywhere but the directory it is given, and
 * then plays the two authorities and the services that state evidence over HTTP. Nothing it does
 * bypasses a check of the control plane or of the services.
 *
 * <p>Usage: {@code java RecoveryBootstrap.java keys <dir>} before the sandbox starts, and
 * {@code java RecoveryBootstrap.java open <dir> <control-url>} once it is up.
 */
public final class RecoveryBootstrap {

    private static final String ENVIRONMENT = "sandbox";
    private static final String DEPLOYMENT = "local-sandbox";
    private static final List<String> KEYS =
            List.of("state", "technical-root", "financial-root", "technical-authority", "financial-authority");
    private static final HttpClient HTTP = HttpClient.newHttpClient();

    private RecoveryBootstrap() {}

    public static void main(String[] args) throws Exception {
        switch (args[0]) {
            case "keys" -> keys(Path.of(args[1]));
            case "open" -> open(Path.of(args[1]), args[2]);
            default -> throw new IllegalArgumentException(args[0]);
        }
    }

    // ---- Keys ----

    private static void keys(Path directory) throws Exception {
        Files.createDirectories(directory);
        for (String name : KEYS) {
            KeyPair pair = KeyPairGenerator.getInstance("Ed25519").generateKeyPair();
            Files.write(directory.resolve(name + ".der"), pair.getPrivate().getEncoded());
            Files.writeString(
                    directory.resolve(name + ".pub"), Base64.getEncoder().encodeToString(pair.getPublic().getEncoded()));
        }
        String env = "EBENYRA_RECOVERY_STATE_PUBLIC_KEY=" + publicKey(directory, "state") + "\n"
                + "EBENYRA_RECOVERY_TECHNICAL_ROOT_FINGERPRINTS=" + fingerprint(publicKey(directory, "technical-root"))
                + "\n"
                + "EBENYRA_RECOVERY_FINANCIAL_ROOT_FINGERPRINTS=" + fingerprint(publicKey(directory, "financial-root"))
                + "\n";
        Files.writeString(directory.resolve("recovery.env"), env);
        // The control plane runs as an unprivileged user and reads the state key from a read-only mount.
        Files.setPosixFilePermissions(
                directory.resolve("state.der"), java.nio.file.attribute.PosixFilePermissions.fromString("rw-r--r--"));
        System.out.println("generated keys in " + directory);
    }

    private static String publicKey(Path directory, String name) throws IOException {
        return Files.readString(directory.resolve(name + ".pub")).trim();
    }

    /** SHA-256 of the 32 bytes of an Ed25519 key, the last 32 bytes of its X.509 encoding. */
    private static String fingerprint(String publicKey) throws GeneralSecurityException {
        byte[] der = Base64.getDecoder().decode(publicKey);
        byte[] raw = java.util.Arrays.copyOfRange(der, der.length - 32, der.length);
        return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(raw));
    }

    private static PrivateKey privateKey(Path directory, String name) throws Exception {
        return KeyFactory.getInstance("Ed25519")
                .generatePrivate(new PKCS8EncodedKeySpec(Files.readAllBytes(directory.resolve(name + ".der"))));
    }

    private static String sign(PrivateKey key, byte[] bytes) throws GeneralSecurityException {
        Signature signature = Signature.getInstance("Ed25519");
        signature.initSign(key);
        signature.update(bytes);
        return Base64.getEncoder().encodeToString(signature.sign());
    }

    // ---- Canonical statements ----

    private static byte[] statement(String type, Map<String, String> fields) {
        List<String[]> lines = new ArrayList<>();
        fields.forEach((name, value) -> lines.add(new String[] {name, value}));
        return lines(type, lines);
    }

    /** A statement whose fields repeat, as the blocks of a trust document do. */
    private static byte[] lines(String type, List<String[]> fields) {
        StringBuilder text = new StringBuilder(type).append('\n');
        fields.forEach(field -> text.append(field[0]).append('=').append(field[1]).append('\n'));
        return text.toString().getBytes(StandardCharsets.UTF_8);
    }

    private static String base64(byte[] bytes) {
        return Base64.getEncoder().encodeToString(bytes);
    }

    private static String second(Instant time) {
        return time.truncatedTo(ChronoUnit.SECONDS).toString();
    }

    // ---- HTTP ----

    private record Answer(int status, String body) {

        String text(String field) {
            Matcher matcher = Pattern.compile("\"" + field + "\":\"([^\"]*)\"").matcher(body);
            if (!matcher.find()) {
                throw new IllegalStateException(field + " is missing in " + body);
            }
            return matcher.group(1);
        }

        String scalar(String field) {
            Matcher matcher = Pattern.compile("\"" + field + "\":(\"[^\"]*\"|[0-9a-z]+)").matcher(body);
            if (!matcher.find()) {
                throw new IllegalStateException(field + " is missing in " + body);
            }
            return matcher.group(1).replace("\"", "");
        }
    }

    private static String control;

    private static String token(String name) {
        return "synthetic-sandbox-" + name + "-token";
    }

    private static Answer call(String method, String path, String who, String json) throws Exception {
        HttpRequest.Builder request = HttpRequest.newBuilder(URI.create(control + "/v1/recovery-control" + path))
                .timeout(Duration.ofSeconds(10))
                .header("Authorization", "Bearer " + token(who))
                .header("Content-Type", "application/json");
        request.method(method, json == null ? HttpRequest.BodyPublishers.noBody() : HttpRequest.BodyPublishers.ofString(json));
        HttpResponse<String> response = HTTP.send(request.build(), HttpResponse.BodyHandlers.ofString());
        return new Answer(response.statusCode(), response.body());
    }

    private static Answer require(Answer answer, String what) {
        if (answer.status() != 200) {
            throw new IllegalStateException(what + " answered " + answer.status() + ": " + answer.body());
        }
        System.out.println("ok - " + what);
        return answer;
    }

    private static void waitFor(String what, int seconds, BooleanSupplierWithException condition) throws Exception {
        Instant deadline = Instant.now().plusSeconds(seconds);
        while (Instant.now().isBefore(deadline)) {
            try {
                if (condition.getAsBoolean()) {
                    System.out.println("ok - " + what);
                    return;
                }
            } catch (IOException e) {
                // The control plane may still be starting.
            }
            Thread.sleep(1000);
        }
        throw new IllegalStateException("Timed out waiting for " + what);
    }

    private interface BooleanSupplierWithException {
        boolean getAsBoolean() throws Exception;
    }

    private static String json(Map<String, String> fields) {
        List<String> parts = new ArrayList<>();
        fields.forEach((name, value) -> parts.add("\"" + name + "\":\"" + value + "\""));
        return "{" + String.join(",", parts) + "}";
    }

    // ---- The flow ----

    private static void open(Path directory, String url) throws Exception {
        control = url;
        Instant now = Instant.now();
        PrivateKey technicalRoot = privateKey(directory, "technical-root");
        PrivateKey financialRoot = privateKey(directory, "financial-root");
        PrivateKey technicalAuthority = privateKey(directory, "technical-authority");
        PrivateKey financialAuthority = privateKey(directory, "financial-authority");

        // The trust document: one technical and one financial authority, signed by both roots.
        List<String[]> trust = new ArrayList<>();
        trust.add(new String[] {"environment", ENVIRONMENT});
        trust.add(new String[] {"deployment", DEPLOYMENT});
        trust.add(new String[] {"version", "1"});
        trust.add(new String[] {"previous-digest", "0".repeat(64)});
        // Keys are listed ordered by identifier.
        authority(trust, "financial-principal", "financial-subject", "FINANCIAL", "financial-key", directory, now);
        authority(trust, "technical-principal", "technical-subject", "TECHNICAL", "technical-key", directory, now);
        byte[] trustBytes = lines("ebenyra-recovery-trust/1", trust);
        Map<String, String> submission = new LinkedHashMap<>();
        submission.put("document", base64(trustBytes));
        submission.put("technicalRootKey", publicKey(directory, "technical-root"));
        submission.put("technicalSignature", sign(technicalRoot, trustBytes));
        submission.put("financialRootKey", publicKey(directory, "financial-root"));
        submission.put("financialSignature", sign(financialRoot, trustBytes));
        waitFor("the control plane accepts a trust document", 60, () -> {
            Answer answer = call("POST", "/trust-documents", "trust-operator", json(submission));
            if (answer.status() == 400 || answer.status() == 403) {
                throw new IllegalStateException("The trust document was refused: " + answer.body());
            }
            return answer.status() == 200 || answer.status() == 409;
        });

        UUID incident = UUID.randomUUID();
        require(
                call("POST", "/incidents", "recovery-operator",
                        json(Map.of("incidentId", incident.toString(), "reason", "sandbox bootstrap"))),
                "the first recovery epoch is initiated");
        String epoch = call("GET", "/state", "recovery-operator", null).scalar("epoch");
        waitFor("the services acknowledge a fenced gate", 180, () -> state("phase").equals("FENCED"));
        require(
                call("POST", "/incidents/" + incident + "/restore-declaration", "recovery-operator",
                        "{\"checkpointSequence\":0,\"restoredServices\":[]}"),
                "nothing is restored");
        advance(incident, "REASSERTING");

        String empty = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(new byte[0]));
        Map<String, String> pass = new LinkedHashMap<>();
        pass.put("incident", incident.toString());
        pass.put("epoch", epoch);
        pass.put("pass", "1");
        pass.put("scope", "ALL");
        pass.put("progressed", "0");
        pass.put("retrying", "0");
        pass.put("escalations", "0");
        pass.put("escalations-digest", empty);
        require(
                call("POST", "/incidents/" + incident + "/evidence", "recovery-transactions",
                        json(Map.of("statement", base64(statement("ebenyra-recovery-reassertion-pass/1", pass))))),
                "the reassertion pass is stated");
        advance(incident, "RECONCILING");

        Map<String, String> run = new LinkedHashMap<>();
        run.put("incident", incident.toString());
        run.put("epoch", epoch);
        run.put("scope", "sandbox");
        run.put("run-id", "bootstrap-run-1");
        run.put("mode", "RECOVERY");
        run.put("checkpoint-sequence", "0");
        run.put("status", "PASSED");
        run.put("run-digest", HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest("bootstrap-run-1".getBytes(StandardCharsets.UTF_8))));
        require(
                call("POST", "/incidents/" + incident + "/evidence", "recovery-reconciliation",
                        json(Map.of("statement", base64(statement("ebenyra-recovery-run/1", run))))),
                "a passed reconciliation run is stated");
        advance(incident, "AWAITING_AUTHORIZATION");

        Answer binding = require(call("GET", "/incidents/" + incident + "/binding", "recovery-operator", null), "the binding is read");
        for (String[] authority : new String[][] {
            {"TECHNICAL", "technical-principal", "technical-subject", "technical-key"},
            {"FINANCIAL", "financial-principal", "financial-subject", "financial-key"}
        }) {
            Map<String, String> approval = new LinkedHashMap<>();
            approval.put("environment", binding.text("environment"));
            approval.put("deployment", binding.text("deployment"));
            approval.put("action", "REOPEN");
            approval.put("incident", binding.text("incidentId"));
            approval.put("epoch", binding.scalar("epoch"));
            approval.put("checkpoint-sequence", binding.scalar("checkpointSequence"));
            approval.put("checkpoint-digest", binding.text("checkpointDigest"));
            approval.put("evidence-digest", binding.text("evidenceDigest"));
            approval.put("control-head", binding.text("controlHead"));
            approval.put("role", authority[0]);
            approval.put("principal", authority[1]);
            approval.put("subject", authority[2]);
            approval.put("key-id", authority[3]);
            approval.put("key-version", "1");
            approval.put("trust-version", binding.scalar("trustVersion"));
            approval.put("nonce", HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(UUID.randomUUID().toString().getBytes(StandardCharsets.UTF_8))).substring(0, 32));
            approval.put("issued-at", second(Instant.now()));
            approval.put("expires-at", second(Instant.now().plusSeconds(3600)));
            byte[] bytes = statement("ebenyra-recovery-approval/1", approval);
            PrivateKey signer = authority[0].equals("TECHNICAL") ? technicalAuthority : financialAuthority;
            require(
                    call("POST", "/incidents/" + incident + "/approvals", "approval-submitter",
                            json(Map.of("statement", base64(bytes), "signature", sign(signer, bytes)))),
                    "the " + authority[0].toLowerCase() + " authority approves");
        }
        require(call("POST", "/incidents/" + incident + "/reopen", "recovery-operator", "{}"), "the epoch is reopened");
        waitFor("every service opens its gate and intake opens", 180, () -> state("intake").equals("true"));
        System.out.println("the sandbox is open in epoch " + epoch);
    }

    private static void authority(
            List<String[]> trust, String principal, String subject, String role, String keyId, Path directory, Instant now)
            throws IOException {
        String name = role.equals("TECHNICAL") ? "technical-authority" : "financial-authority";
        trust.add(new String[] {"principal", principal});
        trust.add(new String[] {"subject", subject});
        trust.add(new String[] {"role", role});
        trust.add(new String[] {"key-id", keyId});
        trust.add(new String[] {"key-version", "1"});
        trust.add(new String[] {
            "public-key",
            Base64.getUrlEncoder().withoutPadding().encodeToString(Base64.getDecoder().decode(publicKey(directory, name)))
        });
        trust.add(new String[] {"not-before", second(now.minus(1, ChronoUnit.DAYS))});
        trust.add(new String[] {"not-after", second(now.plus(30, ChronoUnit.DAYS))});
    }

    private static String state(String field) throws Exception {
        return call("GET", "/state", "recovery-operator", null).scalar(field);
    }

    private static void advance(UUID incident, String phase) throws Exception {
        waitFor("the incident moves to " + phase, 180, () -> call(
                        "POST", "/incidents/" + incident + "/phase", "recovery-operator", "{\"phase\":\"" + phase + "\"}")
                .status() == 200);
    }
}
