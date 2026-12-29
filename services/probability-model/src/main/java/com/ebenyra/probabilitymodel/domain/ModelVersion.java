package com.ebenyra.probabilitymodel.domain;

import com.ebenyra.common.domain.exceptions.Problem;
import java.time.Instant;
import java.util.UUID;

/**
 * One immutable version of a model. Its content never changes; only its state moves, forward, and each move raises the
 * revision. It is usable while approved, not expired and asked about the event revision that it covers.
 */
public record ModelVersion(
        UUID id,
        UUID modelId,
        int number,
        VersionState state,
        long revision,
        Coverage coverage,
        Distribution distribution,
        String assumptions,
        String source,
        String artifactHash) {

    /** How the scenarios are read: the weights are the probabilities of joint counts, with nothing derived. */
    public static final String EVALUATOR = "joint-count/1";

    private static final int MAX_TEXT = 2_000;

    public ModelVersion {
        if (assumptions == null || assumptions.isBlank() || assumptions.length() > MAX_TEXT) {
            throw Problem.invalid("INVALID_VERSION", "The assumptions are stated in at most " + MAX_TEXT);
        }
        if (source == null || source.isBlank() || source.length() > MAX_TEXT) {
            throw Problem.invalid("INVALID_VERSION", "The source is stated in at most " + MAX_TEXT);
        }
    }

    public static ModelVersion draft(
            UUID id,
            UUID modelId,
            int number,
            Coverage coverage,
            Distribution distribution,
            String assumptions,
            String source) {
        return new ModelVersion(
                id,
                modelId,
                number,
                VersionState.DRAFT,
                1,
                coverage,
                distribution,
                assumptions,
                source,
                distribution.hash(coverage));
    }

    public ModelVersion validated(Instant now) {
        require(VersionState.DRAFT);
        requireCurrent(now);
        return moved(VersionState.VALIDATED);
    }

    public ModelVersion approved(Instant now) {
        require(VersionState.VALIDATED);
        requireCurrent(now);
        return moved(VersionState.APPROVED);
    }

    public ModelVersion retired() {
        if (state == VersionState.RETIRED) {
            throw Problem.conflict("MODEL_RETIRED", "The version is already retired");
        }
        return moved(VersionState.RETIRED);
    }

    /** Fails closed: the only path to the probabilities of a version. */
    public void requireUsable(long eventRevision, Instant now) {
        if (state == VersionState.RETIRED) {
            throw Problem.conflict("MODEL_RETIRED", "The version is retired");
        }
        require(VersionState.APPROVED);
        requireCurrent(now);
        if (eventRevision != coverage.eventRevision()) {
            throw Problem.conflict("COVERAGE_MISMATCH", "The version covers another revision of the event");
        }
    }

    /** Whether {@link #requireUsable} would pass. */
    public boolean covers(long eventRevision, Instant now) {
        try {
            requireUsable(eventRevision, now);
            return true;
        } catch (Problem unusable) {
            return false;
        }
    }

    private void require(VersionState expected) {
        if (state != expected) {
            throw Problem.conflict("INVALID_STATE", "The version is " + state + ", not " + expected);
        }
    }

    private void requireCurrent(Instant now) {
        if (!now.isBefore(coverage.validUntil())) {
            throw Problem.conflict("MODEL_EXPIRED", "The coverage of the version has expired");
        }
    }

    private ModelVersion moved(VersionState next) {
        return new ModelVersion(
                id, modelId, number, next, revision + 1, coverage, distribution, assumptions, source, artifactHash);
    }
}
