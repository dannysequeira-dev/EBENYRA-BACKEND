package com.ebenyra.identity.application.port;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/** The second factor and the recovery codes of a subject. Every call is made with the subject row locked. */
public interface Factors {

    /** The confirmed factor. */
    Optional<SecretSealer.Sealed> confirmed(UUID subjectId);

    Optional<SecretSealer.Sealed> pending(UUID subjectId);

    void savePending(UUID subjectId, SecretSealer.Sealed secret);

    /** The pending factor becomes the factor; the step of the confirming code counts as used. */
    void confirm(UUID subjectId, long step, Instant now);

    /** True when this step was not used before; then no earlier or equal step is accepted again. */
    boolean useStep(UUID subjectId, long step);

    void storeCodes(UUID subjectId, List<String> digests);

    /** True for the first use of a code only. */
    boolean useCode(UUID subjectId, String digest, Instant now);

    void drop(UUID subjectId);
}
