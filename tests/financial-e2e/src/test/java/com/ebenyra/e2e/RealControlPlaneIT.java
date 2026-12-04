package com.ebenyra.e2e;

import static org.assertj.core.api.Assertions.assertThat;

import com.ebenyra.e2e.Kernel.Response;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.context.ConfigurableApplicationContext;

/**
 * One authorized reopening against the real recovery control plane, not the stand-in. Every key is generated when
 * the test runs, by the same program that opens the sandbox, and none is stored in the repository. The four
 * financial services start in fresh databases, lease from the real control plane, acknowledge its fence, and open
 * only after two approvals that it verifies with the code of production. The authorities and the evidence of the
 * services are played by that program, as in the sandbox; a real signing tool and real custody do not exist.
 */
class RealControlPlaneIT {

    private static final List<String> FINANCIAL = RealControlPlane.FINANCIAL;

    private static RealControlPlane real;
    private static ConfigurableApplicationContext control;
    private static Kernel kernel;
    private static ConfigurableApplicationContext reconciliation;

    @BeforeAll
    static void startEverything() throws Exception {
        real = RealControlPlane.start();
        control = real.control;
        kernel = real.kernel;
        reconciliation = kernel.startReconciliation();
    }

    @AfterAll
    static void stopEverything() throws Exception {
        try {
            reconciliation.close();
        } finally {
            real.close();
        }
    }

    private static String gate(String service) {
        return RealControlPlane.gate(service);
    }

    @Test
    void oneAuthorizedReopeningOpensTheFourServicesThroughTheRealControlPlane() throws Exception {
        // Nothing is open before the first reopening: the state before the first epoch is not accepted.
        for (String service : FINANCIAL) {
            assertThat(gate(service)).as(service).isEqualTo("0|FENCED");
        }
        UUID wallet = UUID.randomUUID();
        Response refusedBefore = kernel.post(
                Kernel.url(kernel.wallet),
                Kernel.PLAYER_ACCOUNT,
                "/internal/v1/wallets",
                kernel.body("playerRef", wallet, "currency", "XTS"),
                Map.of("Ebenyra-Recovery-Epoch", "0"));
        assertThat(refusedBefore.status()).as(refusedBefore.body().toString()).isEqualTo(503);

        // The sandbox bootstrap: trust document, first incident, evidence, two approvals, reopening.
        String output =
                RealControlPlane.run("open", real.keys(), Kernel.url(control).toString());
        assertThat(output).contains("the epoch is reopened").contains("the sandbox is open in epoch 1");

        for (String service : FINANCIAL) {
            Kernel.await(() -> gate(service), gate -> gate.equals("1|OPEN"));
        }
        // The services verified both approvals themselves and now take work.
        UUID opened = kernel.openWallet();
        String key = Kernel.key();
        Kernel.await(() -> kernel.deposit(opened, "5.00", key), response -> response.status() == 200);
        assertThat(kernel.balance(opened)).isEqualTo(new Kernel.Balance("5.00", "0.00"));

        // An owner command of another epoch than the one the real control plane opened is refused.
        Response stale = kernel.post(
                Kernel.url(kernel.wallet),
                Kernel.TRANSACTIONS,
                "/internal/v1/wallets/" + opened + "/holds",
                kernel.body(
                        "commandKey",
                        "stale-" + UUID.randomUUID(),
                        "operationId",
                        UUID.randomUUID(),
                        "intentHash",
                        Kernel.SYNTHETIC_INTENT,
                        "holdId",
                        UUID.randomUUID(),
                        "amount",
                        "1.00",
                        "currency",
                        "XTS"),
                Map.of("Ebenyra-Recovery-Epoch", "0"));
        assertThat(stale.status()).as(stale.body().toString()).isEqualTo(503);
        assertThat(stale.text("code")).isEqualTo("RECOVERY_EPOCH_MISMATCH");
    }
}
