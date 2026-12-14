package com.ebenyra.common.recoverytrust;

import com.ebenyra.common.domain.exceptions.ErrorKind;
import com.ebenyra.common.domain.exceptions.Problem;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.regex.Pattern;

/**
 * An {@code ebenyra-recovery-state/1} statement: what the recovery control plane tells one service,
 * signed with its state key. Its one definition is shared, so that the side that renders it and the
 * side that verifies it cannot drift apart.
 *
 * <p>A verified statement is fresh because it echoes the challenge that the service just chose. How
 * long it may be relied on is {@code leaseTtlMillis}, which a service counts from the moment it sent
 * the request.
 *
 * @param incident the incident of the current epoch, or {@code -}
 * @param checkpointSequence the checkpoint that the incident restores, or 0
 * @param controlHead the newest control log entry as {@code <sequence>:<digest>}
 * @param authorization digest of the approvals that opened the epoch, or {@code -}
 * @param reopenedAt when the open epoch was reopened, as an RFC 3339 UTC time to the second, or
 *     {@code -}; the expiry of an approval is judged at this time
 * @param reopenedLogSequence the control log entry of the reopening, or 0
 * @param watermarkEpoch the epoch to which the watermark floor belongs, always the signed epoch
 * @param watermarkFloor the highest watermark that an open gate of this service reported in that
 *     epoch, or 0; it says nothing about earlier epochs
 */
public record LeaseStatement(
        String environment,
        String deployment,
        String service,
        String challenge,
        String issuedAt,
        long leaseTtlMillis,
        long epoch,
        String phase,
        boolean intake,
        String incident,
        long checkpointSequence,
        String controlHead,
        long trustVersion,
        String authorization,
        String reopenedAt,
        long reopenedLogSequence,
        long watermarkEpoch,
        long watermarkFloor) {

    public static final String TYPE = "ebenyra-recovery-state/1";

    private static final List<String> NAMES = List.of(
            "environment",
            "deployment",
            "service",
            "challenge",
            "issued-at",
            "lease-ttl-ms",
            "epoch",
            "phase",
            "intake",
            "incident",
            "checkpoint-sequence",
            "control-head",
            "trust-version",
            "authorization",
            "reopened-at",
            "reopened-log-seq",
            "watermark-epoch",
            "watermark-floor");

    private static final Pattern NUMBER = Pattern.compile("0|[1-9][0-9]{0,17}");

    /**
     * What the service already knows and the statement must agree with.
     *
     * @param stateKey Base64 of the public state key of deployment configuration
     * @param epochFloor the lowest epoch that deployment configuration accepts
     * @param gateEpoch the epoch recorded in the database of the service
     */
    public record Expected(
            String environment,
            String deployment,
            String service,
            String challenge,
            String stateKey,
            long epochFloor,
            long gateEpoch) {}

    public byte[] bytes() {
        List<String> values = List.of(
                environment,
                deployment,
                service,
                challenge,
                issuedAt,
                Long.toString(leaseTtlMillis),
                Long.toString(epoch),
                phase,
                Boolean.toString(intake),
                incident,
                Long.toString(checkpointSequence),
                controlHead,
                Long.toString(trustVersion),
                authorization,
                reopenedAt,
                Long.toString(reopenedLogSequence),
                Long.toString(watermarkEpoch),
                Long.toString(watermarkFloor));
        List<CanonicalStatement.Field> fields = new ArrayList<>();
        for (int i = 0; i < NAMES.size(); i++) {
            fields.add(new CanonicalStatement.Field(NAMES.get(i), values.get(i)));
        }
        return new CanonicalStatement(TYPE, fields).bytes();
    }

    /**
     * Accepts a statement only if the configured state key signed these bytes, it answers this very
     * request, and it is not behind what the service knows. Anything else leaves the service without
     * a lease.
     */
    public static LeaseStatement verified(byte[] bytes, String signature, Expected expected) {
        if (!SignedStatements.verifies(bytes, signature, expected.stateKey())) {
            throw unavailable("The state statement is not signed by the configured state key");
        }
        LeaseStatement lease = parse(bytes);
        if (!lease.environment.equals(expected.environment())
                || !lease.deployment.equals(expected.deployment())
                || !lease.service.equals(expected.service())
                || !lease.challenge.equals(expected.challenge())) {
            throw unavailable("The state statement answers another request");
        }
        if (lease.watermarkEpoch != lease.epoch) {
            throw unavailable("The watermark floor belongs to another epoch");
        }
        if (lease.epoch < Math.max(expected.epochFloor(), expected.gateEpoch())) {
            throw new Problem(
                    ErrorKind.UNAVAILABLE,
                    "CONTROL_PLANE_BEHIND",
                    "The control plane is behind what this service already knows",
                    false);
        }
        return lease;
    }

    /** As {@link #verified(byte[], String, Expected)}, with the bytes as Base64. */
    public static LeaseStatement verified(String statement, String signature, Expected expected) {
        try {
            return verified(Base64.getDecoder().decode(statement), signature, expected);
        } catch (IllegalArgumentException e) {
            throw unavailable("The state statement is not Base64");
        }
    }

    private static LeaseStatement parse(byte[] bytes) {
        CanonicalStatement statement = CanonicalStatement.parse(bytes, TYPE, NAMES);
        String intake = statement.value("intake");
        if (!intake.equals("true") && !intake.equals("false")) {
            throw unavailable("The state statement is malformed");
        }
        return new LeaseStatement(
                statement.value("environment"),
                statement.value("deployment"),
                statement.value("service"),
                statement.value("challenge"),
                statement.value("issued-at"),
                number(statement, "lease-ttl-ms"),
                number(statement, "epoch"),
                statement.value("phase"),
                Boolean.parseBoolean(intake),
                statement.value("incident"),
                number(statement, "checkpoint-sequence"),
                statement.value("control-head"),
                number(statement, "trust-version"),
                statement.value("authorization"),
                statement.value("reopened-at"),
                number(statement, "reopened-log-seq"),
                number(statement, "watermark-epoch"),
                number(statement, "watermark-floor"));
    }

    private static long number(CanonicalStatement statement, String name) {
        String value = statement.value(name);
        if (!NUMBER.matcher(value).matches()) {
            throw unavailable("The state statement is malformed");
        }
        return Long.parseLong(value);
    }

    private static Problem unavailable(String reason) {
        return new Problem(ErrorKind.UNAVAILABLE, "RECOVERY_FENCE_UNAVAILABLE", reason, true);
    }
}
