package com.ebenyra.platform.core;

/** Where a service obtains a signed state: the control plane, or a stand-in in a test. */
public interface LeaseSource {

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
     * @throws Problem retryable, if no answer came
     */
    Answer request(String challenge, GateView.State gate);
}
