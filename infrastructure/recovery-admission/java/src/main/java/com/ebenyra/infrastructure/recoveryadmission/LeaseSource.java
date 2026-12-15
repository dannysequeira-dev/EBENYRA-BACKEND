package com.ebenyra.infrastructure.recoveryadmission;

import com.ebenyra.common.recoverytrust.ReopeningVerifier;

/** Where a service obtains a signed state: the control plane, or a stand-in in a test. */
public interface LeaseSource {

    /**
     * The code of the one refusal that a service never retries into acceptance: its watermark is behind
     * the floor that the control plane signed for the same epoch (ADR-019 M5). It is raised as a
     * non-retryable {@link com.ebenyra.common.domain.exceptions.Problem}; every other failure to get an answer is retryable.
     */
    String WATERMARK_REGRESSION = "RECOVERY_WATERMARK_REGRESSION";

    /**
     * What came back, still unverified.
     *
     * @param statement Base64 of the canonical state statement
     * @param signature Base64 of the state key signature
     * @param reopening the proof that an epoch was opened, or null
     */
    record Answer(String statement, String signature, ReopeningVerifier.Proof reopening) {}

    /**
     * Asks for the state, reporting the gate as it was committed before the request.
     *
     * @throws Problem retryable, if no answer came, or with the code {@link #WATERMARK_REGRESSION}
     */
    Answer request(String challenge, GateView.State gate);
}
