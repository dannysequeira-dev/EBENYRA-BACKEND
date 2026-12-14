package com.ebenyra.transactions.integration.http;

import static org.assertj.core.api.Assertions.assertThat;

import com.ebenyra.transactions.domain.core.valueobjects.StepResult;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** How the answer of the Wallet to an effect command is classified, in a reassertion and otherwise. */
class HttpSagaStepsTest {

    private static final JsonMapper JSON = JsonMapper.builder().build();

    private static JsonNode problem(String code, String message) {
        return JSON.readTree("{\"code\":\"" + code + "\",\"message\":\"" + message + "\",\"retryable\":true}");
    }

    @Test
    void aWalletDenialOfAReassertionIsARefusalThatEscalatesAndNeverAnUnknownAnswer() {
        JsonNode deferred = problem("REASSERT_DEFERRED", "The reasserted effect is denied: INSUFFICIENT_FUNDS");

        StepResult result = HttpSagaSteps.classifyWalletAnswer(503, deferred, true);

        assertThat(result).isEqualTo(new StepResult.Refused("INSUFFICIENT_FUNDS"));
    }

    @Test
    void aDeferredDenialWithoutAReadableReasonIsStillARefusal() {
        StepResult result = HttpSagaSteps.classifyWalletAnswer(503, problem("REASSERT_DEFERRED", "x"), true);

        assertThat(result).isEqualTo(new StepResult.Refused("REASSERT_DEFERRED"));
    }

    @Test
    void anOrdinaryOutageOfTheWalletStaysUnknownInAReassertion() {
        assertThat(HttpSagaSteps.classifyWalletAnswer(503, problem("UNAVAILABLE", "Temporarily unavailable"), true))
                .isEqualTo(new StepResult.Unknown("HTTP_503_UNAVAILABLE"));
        assertThat(HttpSagaSteps.classifyWalletAnswer(0, null, true)).isEqualTo(new StepResult.Unknown("NO_RESPONSE"));
    }

    @Test
    void theDeferredCodeMeansNothingOutsideAReassertion() {
        StepResult result = HttpSagaSteps.classifyWalletAnswer(
                503, problem("REASSERT_DEFERRED", "The reasserted effect is denied: INSUFFICIENT_FUNDS"), false);

        assertThat(result).isEqualTo(new StepResult.Unknown("HTTP_503_REASSERT_DEFERRED"));
    }

    @Test
    void anAppliedAndADeniedReceiptKeepTheirMeaning() {
        assertThat(HttpSagaSteps.classifyWalletAnswer(
                        200, JSON.readTree("{\"status\":\"APPLIED\",\"movementId\":\"m-1\"}"), true))
                .isEqualTo(new StepResult.Applied(null, "m-1"));
        assertThat(HttpSagaSteps.classifyWalletAnswer(
                        200, JSON.readTree("{\"status\":\"DENIED\",\"reason\":\"HOLD_DECIDED\"}"), true))
                .isEqualTo(new StepResult.Refused("HOLD_DECIDED"));
    }
}
