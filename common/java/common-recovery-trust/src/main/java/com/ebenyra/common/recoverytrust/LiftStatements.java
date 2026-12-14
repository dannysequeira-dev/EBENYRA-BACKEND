package com.ebenyra.common.recoverytrust;

import com.ebenyra.common.domain.exceptions.Problem;
import com.ebenyra.common.domain.identity.Digests;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.regex.Pattern;

/**
 * The statements of a governed quarantine lift (ADR-021). A lift closes one quarantine of Transactions after a
 * later recovery run showed that the original finding is resolved. It is one request, bound by two signed approvals,
 * authorized by the control plane with its state key and stated as applied by Transactions.
 *
 * <p>Reading a statement says nothing about who signed it: {@link LiftVerifier} does that.
 */
public final class LiftStatements {

    /** The only disposition: the quarantined operation completed by its own recorded intent. */
    public static final String ORIGINAL_INTENT_RESOLVED = "ORIGINAL_INTENT_RESOLVED";

    public static final String ACTION = "LIFT";

    private static final int MAX_BYTES = 8192;
    private static final Pattern NUMBER = Pattern.compile("0|[1-9][0-9]{0,8}");
    private static final Pattern DIGEST = Pattern.compile("[0-9a-f]{64}");
    private static final Pattern NAME = Pattern.compile("[A-Za-z0-9._+-]{1,64}");
    private static final Pattern SCOPE = Pattern.compile("[A-Za-z0-9._+-]{1,80}");
    private static final Pattern HEAD = Pattern.compile("[0-9]{1,9}:[0-9a-f]{64}");
    private static final Pattern NONCE = Pattern.compile("[0-9a-f]{32}");
    private static final List<String> CATEGORIES = List.of("OPERATION", "RESERVATION", "LEGACY");

    private LiftStatements() {}

    static Problem refused(String why) {
        return ReopeningVerifier.refused(why);
    }

    /**
     * Everything that the two authorities approve about one lift. Nothing in it is chosen by the signer: the control
     * plane builds it from the evidence that it kept, so that people sign what was verified.
     *
     * @param incident the incident in which the lift happens, which must be the current one
     * @param quarantineIncident the incident in which the quarantine was made, which may be an earlier one
     * @param quarantineProposal SHA-256 of {@code category:subject:expected-operation:intent-hash}
     * @param quarantineAppliedDigest SHA-256 of the statement by which Transactions said it applied the quarantine
     * @param basisRunDigest the digest that the later run states for itself
     */
    public record Request(
            String environment,
            String deployment,
            String incident,
            long epoch,
            String quarantineIncident,
            long quarantineEpoch,
            String findingId,
            String scope,
            String category,
            String quarantineSubject,
            String expectedOperation,
            String intentHash,
            String quarantineProposal,
            String quarantineAppliedDigest,
            String disposition,
            String basisRunId,
            long basisRunSequence,
            String basisRunDigest,
            long basisCheckpointSequence,
            String controlHead) {

        public static final String TYPE = "ebenyra-recovery-lift-request/1";

        static final List<String> NAMES = List.of(
                "environment",
                "deployment",
                "action",
                "incident",
                "epoch",
                "quarantine-incident",
                "quarantine-epoch",
                "finding-id",
                "scope",
                "category",
                "quarantine-subject",
                "expected-operation",
                "intent-hash",
                "quarantine-proposal",
                "quarantine-applied-digest",
                "disposition",
                "basis-run-id",
                "basis-run-sequence",
                "basis-run-digest",
                "basis-checkpoint-sequence",
                "control-head");

        public byte[] bytes() {
            return statement(TYPE).bytes();
        }

        /** The statement as the text that an authority reads and signs: the same bytes, decoded as UTF-8. */
        public String text() {
            return new String(bytes(), java.nio.charset.StandardCharsets.UTF_8);
        }

        /** SHA-256 of the exact bytes: what an approval names as {@code lift-request}. */
        public String digest() {
            return Digests.sha256Hex(bytes());
        }

        /** The fields in the order of {@link #NAMES}, with the type that an approval or the request itself uses. */
        public CanonicalStatement statement(String type) {
            List<CanonicalStatement.Field> fields = new ArrayList<>();
            fields.add(field("environment", environment));
            fields.add(field("deployment", deployment));
            fields.add(field("action", ACTION));
            fields.add(field("incident", incident));
            fields.add(field("epoch", Long.toString(epoch)));
            fields.add(field("quarantine-incident", quarantineIncident));
            fields.add(field("quarantine-epoch", Long.toString(quarantineEpoch)));
            fields.add(field("finding-id", findingId));
            fields.add(field("scope", scope));
            fields.add(field("category", category));
            fields.add(field("quarantine-subject", quarantineSubject));
            fields.add(field("expected-operation", expectedOperation));
            fields.add(field("intent-hash", intentHash));
            fields.add(field("quarantine-proposal", quarantineProposal));
            fields.add(field("quarantine-applied-digest", quarantineAppliedDigest));
            fields.add(field("disposition", disposition));
            fields.add(field("basis-run-id", basisRunId));
            fields.add(field("basis-run-sequence", Long.toString(basisRunSequence)));
            fields.add(field("basis-run-digest", basisRunDigest));
            fields.add(field("basis-checkpoint-sequence", Long.toString(basisCheckpointSequence)));
            fields.add(field("control-head", controlHead));
            return new CanonicalStatement(type, fields);
        }

        public static Request parse(byte[] bytes) {
            if (bytes.length > MAX_BYTES) {
                throw refused("The lift request is too large");
            }
            return of(CanonicalStatement.parse(bytes, TYPE, NAMES));
        }

        static Request of(CanonicalStatement statement) {
            if (!ACTION.equals(statement.value("action"))) {
                throw refused("Only a lift is stated here");
            }
            String category = statement.value("category");
            if (!CATEGORIES.contains(category)) {
                throw refused("A quarantine is of a known category");
            }
            if (!ORIGINAL_INTENT_RESOLVED.equals(statement.value("disposition"))) {
                throw refused("The only disposition of a lift is " + ORIGINAL_INTENT_RESOLVED);
            }
            return new Request(
                    statement.value("environment"),
                    statement.value("deployment"),
                    uuid(statement, "incident"),
                    number(statement, "epoch"),
                    uuid(statement, "quarantine-incident"),
                    number(statement, "quarantine-epoch"),
                    name(statement, "finding-id"),
                    scopeOf(statement),
                    category,
                    uuid(statement, "quarantine-subject"),
                    uuid(statement, "expected-operation"),
                    hex(statement, "intent-hash"),
                    hex(statement, "quarantine-proposal"),
                    hex(statement, "quarantine-applied-digest"),
                    ORIGINAL_INTENT_RESOLVED,
                    name(statement, "basis-run-id"),
                    number(statement, "basis-run-sequence"),
                    hex(statement, "basis-run-digest"),
                    number(statement, "basis-checkpoint-sequence"),
                    head(statement));
        }
    }

    /**
     * One authority's consent to one lift: the request, the digest of its exact bytes and the signer.
     *
     * @param digest SHA-256 of the exact bytes
     */
    public record Approval(
            Request request,
            String requestDigest,
            String role,
            String principal,
            String subject,
            String keyId,
            long keyVersion,
            long trustVersion,
            String nonce,
            Instant issuedAt,
            Instant expiresAt,
            String digest) {

        public static final String TYPE = "ebenyra-recovery-lift-approval/1";

        static final List<String> SIGNER = List.of(
                "lift-request",
                "role",
                "principal",
                "subject",
                "key-id",
                "key-version",
                "trust-version",
                "nonce",
                "issued-at",
                "expires-at");

        /** The exact bytes that were signed: a statement has one encoding, so they are rebuilt from what was read. */
        public byte[] bytes() {
            return bytes(
                    request, role, principal, subject, keyId, keyVersion, trustVersion, nonce, issuedAt, expiresAt);
        }

        static List<String> names() {
            List<String> names = new ArrayList<>(Request.NAMES);
            names.addAll(SIGNER);
            return names;
        }

        /** The bytes that a signer signs: the fields of the request, then its own. */
        public static byte[] bytes(
                Request request,
                String role,
                String principal,
                String subject,
                String keyId,
                long keyVersion,
                long trustVersion,
                String nonce,
                Instant issuedAt,
                Instant expiresAt) {
            List<CanonicalStatement.Field> fields =
                    new ArrayList<>(request.statement(TYPE).fields());
            fields.add(field("lift-request", request.digest()));
            fields.add(field("role", role));
            fields.add(field("principal", principal));
            fields.add(field("subject", subject));
            fields.add(field("key-id", keyId));
            fields.add(field("key-version", Long.toString(keyVersion)));
            fields.add(field("trust-version", Long.toString(trustVersion)));
            fields.add(field("nonce", nonce));
            fields.add(field("issued-at", issuedAt.toString()));
            fields.add(field("expires-at", expiresAt.toString()));
            return new CanonicalStatement(TYPE, fields).bytes();
        }

        public static Approval parse(byte[] bytes) {
            if (bytes.length > MAX_BYTES) {
                throw refused("The approval is too large");
            }
            CanonicalStatement statement = CanonicalStatement.parse(bytes, TYPE, names());
            Request request = Request.of(statement);
            String stated = hex(statement, "lift-request");
            if (!request.digest().equals(stated)) {
                throw refused("The approval names a lift request that is not the one it states");
            }
            String nonce = statement.value("nonce");
            if (!NONCE.matcher(nonce).matches()) {
                throw refused("The nonce is not well formed");
            }
            String role = statement.value("role");
            if (!role.equals("TECHNICAL") && !role.equals("FINANCIAL")) {
                throw refused("A role is TECHNICAL or FINANCIAL");
            }
            return new Approval(
                    request,
                    stated,
                    role,
                    statement.value("principal"),
                    statement.value("subject"),
                    statement.value("key-id"),
                    number(statement, "key-version"),
                    number(statement, "trust-version"),
                    nonce,
                    time(statement, "issued-at"),
                    time(statement, "expires-at"),
                    Digests.sha256Hex(bytes));
        }
    }

    /**
     * The control plane's decision that two valid approvals exist for one lift. It is signed with the state key, which
     * alone authorizes nothing: Transactions also verifies the two approvals against its own roots.
     */
    public record Authorization(
            String environment,
            String deployment,
            String incident,
            long epoch,
            String findingId,
            String liftRequest,
            String approvals,
            String technical,
            String financial,
            long trustVersion,
            Instant authorizedAt,
            String digest) {

        public static final String TYPE = "ebenyra-recovery-lift-authorization/1";

        private static final List<String> NAMES = List.of(
                "environment",
                "deployment",
                "incident",
                "epoch",
                "finding-id",
                "lift-request",
                "approvals",
                "technical",
                "financial",
                "trust-version",
                "authorized-at");

        public static byte[] bytes(
                String environment,
                String deployment,
                String incident,
                long epoch,
                String findingId,
                String liftRequest,
                String approvals,
                String technical,
                String financial,
                long trustVersion,
                Instant authorizedAt) {
            return new CanonicalStatement(
                            TYPE,
                            List.of(
                                    field("environment", environment),
                                    field("deployment", deployment),
                                    field("incident", incident),
                                    field("epoch", Long.toString(epoch)),
                                    field("finding-id", findingId),
                                    field("lift-request", liftRequest),
                                    field("approvals", approvals),
                                    field("technical", technical),
                                    field("financial", financial),
                                    field("trust-version", Long.toString(trustVersion)),
                                    field("authorized-at", authorizedAt.toString())))
                    .bytes();
        }

        /** The exact bytes that were signed: a statement has one encoding, so they are rebuilt from what was read. */
        public byte[] bytes() {
            return bytes(
                    environment,
                    deployment,
                    incident,
                    epoch,
                    findingId,
                    liftRequest,
                    approvals,
                    technical,
                    financial,
                    trustVersion,
                    authorizedAt);
        }

        public static Authorization parse(byte[] bytes) {
            if (bytes.length > MAX_BYTES) {
                throw refused("The authorization is too large");
            }
            CanonicalStatement statement = CanonicalStatement.parse(bytes, TYPE, NAMES);
            return new Authorization(
                    statement.value("environment"),
                    statement.value("deployment"),
                    uuid(statement, "incident"),
                    number(statement, "epoch"),
                    name(statement, "finding-id"),
                    hex(statement, "lift-request"),
                    hex(statement, "approvals"),
                    hex(statement, "technical"),
                    hex(statement, "financial"),
                    number(statement, "trust-version"),
                    time(statement, "authorized-at"),
                    Digests.sha256Hex(bytes));
        }
    }

    /**
     * What Transactions states to the control plane once it holds the lift in its own database.
     *
     * @param authorization the digest of the authorization that it applied
     */
    public record Applied(
            String incident, long epoch, String findingId, String liftRequest, String authorization, String digest) {

        public static final String TYPE = "ebenyra-recovery-lift-applied/1";

        private static final List<String> NAMES =
                List.of("incident", "epoch", "finding-id", "lift-request", "authorization");

        /** Whether the bytes begin as an applied statement, so that a router can send them to the right reader. */
        public static boolean isApplied(byte[] bytes) {
            byte[] head = (TYPE + "\n").getBytes(java.nio.charset.StandardCharsets.UTF_8);
            return bytes.length >= head.length && java.util.Arrays.equals(bytes, 0, head.length, head, 0, head.length);
        }

        public static byte[] bytes(
                String incident, long epoch, String findingId, String liftRequest, String authorization) {
            return new CanonicalStatement(
                            TYPE,
                            List.of(
                                    field("incident", incident),
                                    field("epoch", Long.toString(epoch)),
                                    field("finding-id", findingId),
                                    field("lift-request", liftRequest),
                                    field("authorization", authorization)))
                    .bytes();
        }

        public static Applied parse(byte[] bytes) {
            if (bytes.length > MAX_BYTES) {
                throw refused("The statement is too large");
            }
            CanonicalStatement statement = CanonicalStatement.parse(bytes, TYPE, NAMES);
            return new Applied(
                    uuid(statement, "incident"),
                    number(statement, "epoch"),
                    name(statement, "finding-id"),
                    hex(statement, "lift-request"),
                    hex(statement, "authorization"),
                    Digests.sha256Hex(bytes));
        }
    }

    private static CanonicalStatement.Field field(String name, String value) {
        return new CanonicalStatement.Field(name, value);
    }

    private static long number(CanonicalStatement statement, String name) {
        String value = statement.value(name);
        if (!NUMBER.matcher(value).matches()) {
            throw refused("A number has no sign and no leading zero");
        }
        return Long.parseLong(value);
    }

    private static Instant time(CanonicalStatement statement, String name) {
        return StatementTimes.parse(statement.value(name))
                .orElseThrow(() -> refused("A time is an RFC 3339 UTC time to the second"));
    }

    private static String hex(CanonicalStatement statement, String name) {
        String value = statement.value(name);
        if (!DIGEST.matcher(value).matches()) {
            throw refused("A digest is 64 lowercase hexadecimal characters");
        }
        return value;
    }

    private static String name(CanonicalStatement statement, String name) {
        String value = statement.value(name);
        if (!NAME.matcher(value).matches()) {
            throw refused("A name is up to 64 letters, digits and . _ + -");
        }
        return value;
    }

    private static String scopeOf(CanonicalStatement statement) {
        String value = statement.value("scope");
        if (!SCOPE.matcher(value).matches()) {
            throw refused("A scope is up to 80 letters, digits and . _ + -");
        }
        return value;
    }

    private static String head(CanonicalStatement statement) {
        String value = statement.value("control-head");
        if (!HEAD.matcher(value).matches()) {
            throw refused("A control log head is a sequence and a digest");
        }
        return value;
    }

    private static String uuid(CanonicalStatement statement, String name) {
        String value = statement.value(name);
        try {
            if (UUID.fromString(value).toString().equals(value)) {
                return value;
            }
        } catch (IllegalArgumentException e) {
            // refused below
        }
        throw refused("A value that names an incident, a subject or an operation is an identifier");
    }
}
