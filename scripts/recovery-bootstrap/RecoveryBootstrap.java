import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFileAttributeView;
import java.nio.file.attribute.PosixFilePermissions;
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
 * Sandbox only. Opens a deployment of the synthetic sandbox through the real recovery control plane. It
 * generates every key when it runs and plays the two roots, the two authorities and the operators of the
 * control plane. Nothing it does bypasses a check of the control plane or of the services.
 *
 * <p>Every step is its own invocation, and each invocation loads only the one key or the one credential
 * that it needs, so that no invocation holds two roots, both authorities or an evidence credential, unless
 * it is the stand-in for the evidence below. This separates the credentials of the sandbox; it is not
 * custody. The keys are files of a directory that the person who runs the sandbox owns.
 *
 * <p>Layout of the directory that every command is given:
 * <pre>
 *   state/state.der                the state signing key, the only file that the control plane mounts
 *   roots/technical/key.der        the technical root, read by sign-trust technical only
 *   roots/financial/key.der        the financial root, read by sign-trust financial only
 *   authorities/technical/key.der  the technical authority, read by sign-approval technical only
 *   authorities/financial/key.der  the financial authority, read by sign-approval financial only
 *   public/                        public keys and recovery.env: nothing secret
 *   work/                          statements and signatures that pass from one step to the next
 * </pre>
 *
 * <p>Usage: {@code java RecoveryBootstrap.java <command> <dir> [arguments]}. Commands: {@code keys},
 * {@code trust-document}, {@code sign-trust <technical|financial>}, {@code submit-trust <url>},
 * {@code initiate <url>}, {@code declare <url>}, {@code advance <url> <phase>},
 * {@code stand-in-evidence <url> <reassertion|run>}, {@code binding <url>},
 * {@code sign-approval <technical|financial>}, {@code submit-approvals <url>}, {@code reopen <url>}, the two
 * steps of a governed quarantine lift (ADR-021) {@code sign-lift <technical|financial>} and
 * {@code submit-lift-approvals <url> <finding>}, and
 * {@code open <url>}, which runs all of them one after the other, each as an invocation of its own.
 */
public final class RecoveryBootstrap {

    private static final String ENVIRONMENT = "sandbox";
    private static final String DEPLOYMENT = "local-sandbox";
    private static final List<String> ROLES = List.of("technical", "financial");
    private static final HttpClient HTTP = HttpClient.newHttpClient();

    private RecoveryBootstrap() {}

    public static void main(String[] args) throws Exception {
        Path directory = Path.of(args[1]);
        switch (args[0]) {
            case "keys" -> keys(directory);
            case "trust-document" -> trustDocument(directory);
            case "sign-trust" -> signTrust(directory, role(args[2]));
            case "submit-trust" -> submitTrust(directory, args[2]);
            case "initiate" -> initiate(directory, args[2]);
            case "declare" -> declare(directory, args[2]);
            case "advance" -> advance(directory, args[2], args[3]);
            case "stand-in-evidence" -> standInEvidence(directory, args[2], args[3]);
            case "binding" -> binding(directory, args[2]);
            case "sign-approval" -> signApproval(directory, role(args[2]));
            case "sign-lift" -> signLift(directory, role(args[2]));
            case "submit-lift-approvals" -> submitLiftApprovals(directory, args[2], args[3]);
            case "submit-approvals" -> submitApprovals(directory, args[2]);
            case "reopen" -> reopen(directory, args[2]);
            case "open" -> open(args[1], args[2]);
            default -> throw new IllegalArgumentException(args[0]);
        }
    }

    private static String role(String name) {
        if (!ROLES.contains(name)) {
            throw new IllegalArgumentException("A role is technical or financial: " + name);
        }
        return name;
    }

    // ---- Keys ----

    /** Owner only, where the file system has owners. A Windows file system has none, and nothing is restricted there. */
    private static void restrict(Path path, String mode) throws IOException {
        PosixFileAttributeView view = Files.getFileAttributeView(path, PosixFileAttributeView.class);
        if (view != null) {
            view.setPermissions(PosixFilePermissions.fromString(mode));
        }
    }

    private static Path directory(Path base, String relative, String mode) throws IOException {
        Path path = base.resolve(relative);
        Files.createDirectories(path);
        restrict(path, mode);
        return path;
    }

    private static void keys(Path base) throws Exception {
        Files.createDirectories(base);
        // The control plane runs as an unprivileged user that is not the owner. It reads the state key from a
        // read-only mount of state/, and from nothing else: no other directory is ever mounted into it.
        Path state = directory(base, "state", "rwxr-xr-x");
        Path publicKeys = directory(base, "public", "rwxr-xr-x");
        directory(base, "work", "rwx------");
        directory(base, "roots", "rwx------");
        directory(base, "authorities", "rwx------");
        for (String role : ROLES) {
            directory(base, "roots/" + role, "rwx------");
            directory(base, "authorities/" + role, "rwx------");
        }
        generate(state.resolve("state.der"), publicKeys.resolve("state.pub"), "rw-r--r--");
        for (String role : ROLES) {
            generate(base.resolve("roots/" + role + "/key.der"), publicKeys.resolve(role + "-root.pub"), "rw-------");
            generate(
                    base.resolve("authorities/" + role + "/key.der"),
                    publicKeys.resolve(role + "-authority.pub"),
                    "rw-------");
        }
        String env = "EBENYRA_RECOVERY_STATE_PUBLIC_KEY=" + publicKey(base, "state") + "\n"
                + "EBENYRA_RECOVERY_TECHNICAL_ROOT_FINGERPRINTS=" + fingerprint(publicKey(base, "technical-root"))
                + "\n"
                + "EBENYRA_RECOVERY_FINANCIAL_ROOT_FINGERPRINTS=" + fingerprint(publicKey(base, "financial-root"))
                + "\n";
        Path envFile = publicKeys.resolve("recovery.env");
        Files.writeString(envFile, env);
        restrict(envFile, "rw-r--r--");
        System.out.println("generated keys in " + base);
    }

    private static void generate(Path privateFile, Path publicFile, String mode) throws Exception {
        KeyPair pair = KeyPairGenerator.getInstance("Ed25519").generateKeyPair();
        Files.write(privateFile, pair.getPrivate().getEncoded());
        restrict(privateFile, mode);
        Files.writeString(publicFile, Base64.getEncoder().encodeToString(pair.getPublic().getEncoded()));
        restrict(publicFile, "rw-r--r--");
    }

    private static String publicKey(Path base, String name) throws IOException {
        return Files.readString(base.resolve("public/" + name + ".pub")).trim();
    }

    /** SHA-256 of the 32 bytes of an Ed25519 key, the last 32 bytes of its X.509 encoding. */
    private static String fingerprint(String publicKey) throws GeneralSecurityException {
        byte[] der = Base64.getDecoder().decode(publicKey);
        byte[] raw = java.util.Arrays.copyOfRange(der, der.length - 32, der.length);
        return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(raw));
    }

    private static PrivateKey privateKey(Path file) throws Exception {
        return KeyFactory.getInstance("Ed25519").generatePrivate(new PKCS8EncodedKeySpec(Files.readAllBytes(file)));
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

    // ---- What passes from one step to the next ----

    private static void put(Path base, String name, String value) throws IOException {
        Files.writeString(base.resolve("work/" + name), value);
    }

    private static String get(Path base, String name) throws IOException {
        return Files.readString(base.resolve("work/" + name));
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

    private static Answer call(String method, String path, String who, String json) throws Exception {
        HttpRequest.Builder request = HttpRequest.newBuilder(URI.create(control + "/v1/recovery-control" + path))
                .timeout(Duration.ofSeconds(10))
                .header("Authorization", "Bearer synthetic-sandbox-" + who + "-token")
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

    private static String state(String field) throws Exception {
        return call("GET", "/state", "recovery-operator", null).scalar(field);
    }

    // ---- The steps ----

    /** The trust document: one technical and one financial authority. It holds public keys only. */
    private static void trustDocument(Path base) throws Exception {
        Instant now = Instant.now();
        List<String[]> trust = new ArrayList<>();
        trust.add(new String[] {"environment", ENVIRONMENT});
        trust.add(new String[] {"deployment", DEPLOYMENT});
        trust.add(new String[] {"version", "1"});
        trust.add(new String[] {"previous-digest", "0".repeat(64)});
        // Keys are listed ordered by identifier.
        authority(trust, "financial-principal", "financial-subject", "FINANCIAL", "financial-key", base, now);
        authority(trust, "technical-principal", "technical-subject", "TECHNICAL", "technical-key", base, now);
        put(base, "trust-document", base64(lines("ebenyra-recovery-trust/1", trust)));
        System.out.println("ok - the trust document is written");
    }

    private static void authority(
            List<String[]> trust, String principal, String subject, String role, String keyId, Path base, Instant now)
            throws IOException {
        String name = role.toLowerCase() + "-authority";
        trust.add(new String[] {"principal", principal});
        trust.add(new String[] {"subject", subject});
        trust.add(new String[] {"role", role});
        trust.add(new String[] {"key-id", keyId});
        trust.add(new String[] {"key-version", "1"});
        trust.add(new String[] {
            "public-key",
            Base64.getUrlEncoder().withoutPadding().encodeToString(Base64.getDecoder().decode(publicKey(base, name)))
        });
        trust.add(new String[] {"not-before", second(now.minus(1, ChronoUnit.DAYS))});
        trust.add(new String[] {"not-after", second(now.plus(30, ChronoUnit.DAYS))});
    }

    /** Loads one root key and nothing else. */
    private static void signTrust(Path base, String role) throws Exception {
        PrivateKey root = privateKey(base.resolve("roots/" + role + "/key.der"));
        byte[] document = Base64.getDecoder().decode(get(base, "trust-document"));
        put(base, "trust-" + role + ".sig", sign(root, document));
        System.out.println("ok - the " + role + " root signs the trust document");
    }

    /** Holds the credential of the trust operator and no key. */
    private static void submitTrust(Path base, String url) throws Exception {
        control = url;
        Map<String, String> submission = new LinkedHashMap<>();
        submission.put("document", get(base, "trust-document"));
        submission.put("technicalRootKey", publicKey(base, "technical-root"));
        submission.put("technicalSignature", get(base, "trust-technical.sig"));
        submission.put("financialRootKey", publicKey(base, "financial-root"));
        submission.put("financialSignature", get(base, "trust-financial.sig"));
        waitFor("the control plane accepts a trust document", 60, () -> {
            Answer answer = call("POST", "/trust-documents", "trust-operator", json(submission));
            if (answer.status() == 400 || answer.status() == 403) {
                throw new IllegalStateException("The trust document was refused: " + answer.body());
            }
            return answer.status() == 200 || answer.status() == 409;
        });
    }

    /** Holds the credential of the recovery operator and no key. */
    private static void initiate(Path base, String url) throws Exception {
        control = url;
        UUID incident = UUID.randomUUID();
        require(
                call("POST", "/incidents", "recovery-operator",
                        json(Map.of("incidentId", incident.toString(), "reason", "sandbox bootstrap"))),
                "the first recovery epoch is initiated");
        put(base, "incident", incident.toString());
        put(base, "epoch", state("epoch"));
    }

    private static void declare(Path base, String url) throws Exception {
        control = url;
        UUID incident = UUID.fromString(get(base, "incident"));
        waitFor("the services acknowledge a fenced gate", 180, () -> state("phase").equals("FENCED"));
        require(
                call("POST", "/incidents/" + incident + "/restore-declaration", "recovery-operator",
                        "{\"checkpointSequence\":0,\"restoredServices\":[]}"),
                "nothing is restored");
    }

    private static void advance(Path base, String url, String phase) throws Exception {
        control = url;
        UUID incident = UUID.fromString(get(base, "incident"));
        waitFor("the incident moves to " + phase, 180, () -> call(
                        "POST", "/incidents/" + incident + "/phase", "recovery-operator", "{\"phase\":\"" + phase + "\"}")
                .status() == 200);
    }

    // BEGIN STAND-IN EVIDENCE
    // The only code that holds the credentials of Transactions and Reconciliation to the control plane. It is a
    // stand-in of this sandbox and nothing else: the control plane cannot tell it from the services, because the
    // credential is the whole identity. The reassertion pass is Transactions' to state and the passed run is
    // Reconciliation's, and the shipped sandbox gives no credential the permission to start either (a restore
    // reassertion needs a permission that no shipped credential holds). Replacing the stand-in with the real
    // endpoints, and with workload-signed statements, is a later slice. Production gives each
    // workload its own credential and this program has none of them.
    private static void standInEvidence(Path base, String url, String which) throws Exception {
        control = url;
        UUID incident = UUID.fromString(get(base, "incident"));
        String epoch = get(base, "epoch");
        String empty = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(new byte[0]));
        switch (which) {
            case "reassertion" -> {
                Map<String, String> pass = new LinkedHashMap<>();
                pass.put("incident", incident.toString());
                pass.put("epoch", epoch);
                pass.put("pass", "1");
                pass.put("scope", "ALL");
                pass.put("progressed", "0");
                pass.put("retrying", "0");
                pass.put("escalations", "0");
                pass.put("escalations-digest", empty);
                // The pass examined an inventory of no operation: the sandbox holds none.
                pass.put("inventory-count", "0");
                pass.put("inventory-digest", empty);
                pass.put("unfinished-after", "0");
                pass.put("examined", "0");
                require(
                        call("POST", "/incidents/" + incident + "/evidence", "recovery-transactions",
                                json(Map.of("statement", base64(statement("ebenyra-recovery-reassertion-pass/2", pass))))),
                        "the reassertion pass is stated (sandbox stand-in for Transactions)");
            }
            case "run" -> {
                // A run asks for its ticket first, as Reconciliation does, and states the sequence it got. The scope
                // is a tenant and a book, like the scope of every real run.
                String tenant = "00000000-0000-4000-8000-0000000000a1";
                String book = "00000000-0000-4000-8000-0000000000b1";
                Answer ticket = require(
                        call("POST", "/incidents/" + incident + "/runs", "recovery-reconciliation",
                                json(Map.of("tenantId", tenant, "bookId", book))),
                        "a ticket for a run is issued (sandbox stand-in for Reconciliation)");
                Map<String, String> run = new LinkedHashMap<>();
                run.put("incident", incident.toString());
                run.put("epoch", epoch);
                run.put("scope", tenant + "." + book);
                run.put("run-id", "bootstrap-run-1");
                run.put("mode", "RECOVERY");
                run.put("checkpoint-sequence", "0");
                run.put("status", "PASSED");
                run.put("run-digest", HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                        .digest("bootstrap-run-1".getBytes(StandardCharsets.UTF_8))));
                run.put("run-sequence", ticket.scalar("runSequence"));
                // Nothing was found and nothing was left unexamined, which is what a passed run counts.
                run.put("consistent", "0");
                run.put("in-flight", "0");
                run.put("uncertain", "0");
                run.put("inconclusive", "0");
                run.put("discrepant", "0");
                run.put("orphans", "0");
                run.put("finding-count", "0");
                // It read no pending operation in its scope.
                run.put("pending-operations", "0");
                run.put("pending-operations-digest", empty);
                require(
                        call("POST", "/incidents/" + incident + "/evidence", "recovery-reconciliation",
                                json(Map.of("statement", base64(statement("ebenyra-recovery-run/3", run))))),
                        "a passed reconciliation run is stated (sandbox stand-in for Reconciliation)");
            }
            default -> throw new IllegalArgumentException(which);
        }
    }
    // END STAND-IN EVIDENCE

    private static void binding(Path base, String url) throws Exception {
        control = url;
        UUID incident = UUID.fromString(get(base, "incident"));
        put(base, "binding", require(
                        call("GET", "/incidents/" + incident + "/binding", "recovery-operator", null),
                        "the binding is read")
                .body());
    }

    /** Loads one authority key and nothing else. It reads the binding that the control plane rendered. */
    private static void signApproval(Path base, String role) throws Exception {
        PrivateKey signer = privateKey(base.resolve("authorities/" + role + "/key.der"));
        Answer binding = new Answer(200, get(base, "binding"));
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
        approval.put("role", role.toUpperCase());
        approval.put("principal", role + "-principal");
        approval.put("subject", role + "-subject");
        approval.put("key-id", role + "-key");
        approval.put("key-version", "1");
        approval.put("trust-version", binding.scalar("trustVersion"));
        approval.put("nonce", HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                .digest(UUID.randomUUID().toString().getBytes(StandardCharsets.UTF_8))).substring(0, 32));
        approval.put("issued-at", second(Instant.now()));
        approval.put("expires-at", second(Instant.now().plusSeconds(3600)));
        byte[] bytes = statement("ebenyra-recovery-approval/1", approval);
        put(base, "approval-" + role, json(Map.of("statement", base64(bytes), "signature", sign(signer, bytes))));
        System.out.println("ok - the " + role + " authority signs its approval");
    }

    /**
     * Loads one authority key and nothing else. It reads the lift request that the control plane built (the file
     * {@code lift-request} holds the answer of the control plane to the request of the lift) and signs the approval of
     * that exact request, so that what is signed is what the control plane verified and kept. ADR-021.
     */
    private static void signLift(Path base, String role) throws Exception {
        PrivateKey signer = privateKey(base.resolve("authorities/" + role + "/key.der"));
        Answer lift = new Answer(200, get(base, "lift-request"));
        String request = lift.text("request").replace("\\n", "\n");
        String[] lines = request.split("\n");
        List<String[]> fields = new ArrayList<>();
        for (int i = 1; i < lines.length; i++) {
            int at = lines[i].indexOf('=');
            fields.add(new String[] {lines[i].substring(0, at), lines[i].substring(at + 1)});
        }
        fields.add(new String[] {"lift-request", HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                .digest(request.getBytes(StandardCharsets.UTF_8)))});
        fields.add(new String[] {"role", role.toUpperCase()});
        fields.add(new String[] {"principal", role + "-principal"});
        fields.add(new String[] {"subject", role + "-subject"});
        fields.add(new String[] {"key-id", role + "-key"});
        fields.add(new String[] {"key-version", "1"});
        fields.add(new String[] {"trust-version", lift.scalar("trustVersion")});
        fields.add(new String[] {"nonce", HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                .digest(UUID.randomUUID().toString().getBytes(StandardCharsets.UTF_8))).substring(0, 32)});
        fields.add(new String[] {"issued-at", second(Instant.now())});
        fields.add(new String[] {"expires-at", second(Instant.now().plusSeconds(3600))});
        byte[] bytes = lines("ebenyra-recovery-lift-approval/1", fields);
        put(base, "lift-approval-" + role, json(Map.of("statement", base64(bytes), "signature", sign(signer, bytes))));
        System.out.println("ok - the " + role + " authority signs its approval of the lift");
    }

    /** Holds the credential of the approval submitter and no key. */
    private static void submitLiftApprovals(Path base, String url, String finding) throws Exception {
        control = url;
        UUID incident = UUID.fromString(get(base, "incident"));
        for (String role : ROLES) {
            require(
                    call("POST", "/incidents/" + incident + "/lifts/" + finding + "/approvals", "approval-submitter",
                            get(base, "lift-approval-" + role)),
                    "the " + role + " authority approval of the lift is submitted");
        }
    }

    /** Holds the credential of the approval submitter and no key. */
    private static void submitApprovals(Path base, String url) throws Exception {
        control = url;
        UUID incident = UUID.fromString(get(base, "incident"));
        for (String role : ROLES) {
            require(
                    call("POST", "/incidents/" + incident + "/approvals", "approval-submitter", get(base, "approval-" + role)),
                    "the " + role + " authority approval is submitted");
        }
    }

    private static void reopen(Path base, String url) throws Exception {
        control = url;
        UUID incident = UUID.fromString(get(base, "incident"));
        require(call("POST", "/incidents/" + incident + "/reopen", "recovery-operator", "{}"), "the epoch is reopened");
        waitFor("every service opens its gate and intake opens", 180, () -> state("intake").equals("true"));
        System.out.println("the sandbox is open in epoch " + get(base, "epoch"));
    }

    // ---- The whole flow, one invocation per step ----

    /** The steps of the flow, in order. A caller that wants every step in a container of its own runs these itself. */
    private static final List<List<String>> FLOW = List.of(
            List.of("trust-document"),
            List.of("sign-trust", "technical"),
            List.of("sign-trust", "financial"),
            List.of("submit-trust", "@url"),
            List.of("initiate", "@url"),
            List.of("declare", "@url"),
            List.of("advance", "@url", "REASSERTING"),
            List.of("stand-in-evidence", "@url", "reassertion"),
            List.of("advance", "@url", "RECONCILING"),
            List.of("stand-in-evidence", "@url", "run"),
            List.of("advance", "@url", "AWAITING_AUTHORIZATION"),
            List.of("binding", "@url"),
            List.of("sign-approval", "technical"),
            List.of("sign-approval", "financial"),
            List.of("submit-approvals", "@url"),
            List.of("reopen", "@url"));

    private static void open(String directory, String url) throws Exception {
        String source = null;
        for (String token : System.getProperty("sun.java.command", "").split(" ")) {
            if (token.endsWith("RecoveryBootstrap.java")) {
                source = token;
            }
        }
        if (source == null) {
            throw new IllegalStateException("The program must run as a source file to start its own steps");
        }
        for (List<String> step : FLOW) {
            List<String> command = new ArrayList<>(List.of(
                    Path.of(System.getProperty("java.home"), "bin", "java").toString(), source, step.getFirst(), directory));
            step.stream().skip(1).forEach(argument -> command.add(argument.equals("@url") ? url : argument));
            Process process = new ProcessBuilder(command).inheritIO().start();
            if (process.waitFor() != 0) {
                throw new IllegalStateException("The step failed: " + step);
            }
        }
    }
}
