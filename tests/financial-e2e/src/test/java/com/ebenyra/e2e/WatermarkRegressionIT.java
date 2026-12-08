package com.ebenyra.e2e;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.jdbc.core.simple.JdbcClient;

/**
 * The database of one financial service is restored from an older dump while the sandbox stays open in the same
 * epoch, with the real control plane (ADR-019 M5). Its counter is set back below the floor that the control plane
 * signed for it, so the control plane refuses its lease and the service fences itself and stays fenced, even after
 * its counter has caught up. The restore here is a dump taken while the service was open, so the gate row is open in
 * the current epoch, as after an undeclared restore.
 *
 * <p>A restore of the control plane database or of the whole stack is not detected by this (ADR-023, not built).
 */
class WatermarkRegressionIT {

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

    private static long control(String sql) {
        return control.getBean(JdbcClient.class).sql(sql).query(Long.class).single();
    }

    private static long walletCounter() {
        return Long.parseLong(Databases.value("wallet", "SELECT last_value FROM recovery_watermark"));
    }

    private static long walletFloor() {
        return control("SELECT max_seen FROM service_watermark WHERE service = 'wallet' AND floor_epoch = 1");
    }

    /** The wallet takes a regular command only under a valid lease; opening a wallet is one. */
    private static Kernel.Response openingAWallet() {
        return kernel.post(
                Kernel.url(kernel.wallet),
                Kernel.PLAYER_ACCOUNT,
                "/internal/v1/wallets",
                kernel.body("playerRef", UUID.randomUUID(), "currency", "XTS"));
    }

    @Test
    void aWalletDatabaseRestoredWithinTheEpochIsRefusedByTheControlPlaneAndStaysFenced() throws Exception {
        String output =
                RealControlPlane.run("open", real.keys(), Kernel.url(control).toString());
        assertThat(output).contains("the sandbox is open in epoch 1");
        for (String service : RealControlPlane.FINANCIAL) {
            Kernel.await(() -> RealControlPlane.gate(service), gate -> gate.equals("1|OPEN"));
        }
        Kernel.await(() -> openingAWallet().status(), status -> status == 200);

        Databases.dump("wallet");
        long dumped = walletCounter();
        // The service keeps asking, so its counter and the floor move on past what the dump holds.
        Kernel.await(() -> walletFloor(), floor -> floor > dumped + 3);
        assertThat(control("SELECT count(*) FROM control_log WHERE kind = 'WATERMARK_REGRESSION'"))
                .isZero();

        Databases.dropAndRestore("wallet");

        // The control plane saw the counter below the floor of the same epoch, and said so once in its log.
        Kernel.await(
                () -> control("SELECT count(*) FROM control_log WHERE kind = 'WATERMARK_REGRESSION'"),
                entries -> entries >= 1);
        assertThat(control("SELECT regression_count FROM service_watermark WHERE service = 'wallet'"
                        + " AND floor_epoch = 1"))
                .isPositive();
        assertThat(control("SELECT count(*) FROM service_watermark WHERE service <> 'wallet' AND regression_count > 0"))
                .isZero();
        // No incident was started and the epoch did not move.
        assertThat(control("SELECT epoch FROM control_head")).isEqualTo(1);
        assertThat(control("SELECT count(*) FROM recovery_incident")).isEqualTo(1);

        // The wallet fenced itself: its gate row says open, but it holds no lease and refuses work.
        Kernel.await(() -> openingAWallet().status(), status -> status == 503);

        // It stays fenced after the restored counter has caught up with the old floor.
        long floor = walletFloor();
        Kernel.await(() -> walletCounter(), counter -> counter > floor + 2);
        for (int attempt = 0; attempt < 5; attempt++) {
            Kernel.Response refused = openingAWallet();
            assertThat(refused.status()).as(refused.body().toString()).isEqualTo(503);
            assertThat(refused.text("code")).isEqualTo("RECOVERY_FENCE_UNAVAILABLE");
            Thread.sleep(300);
        }
        assertThat(control("SELECT count(*) FROM control_log WHERE kind = 'WATERMARK_REGRESSION'"))
                .isLessThanOrEqualTo(2);
        // The other services still hold their leases.
        List<String> others = List.of("ledger", "transactions", "reconciliation");
        for (String service : others) {
            assertThat(RealControlPlane.gate(service)).as(service).isEqualTo("1|OPEN");
        }
    }
}
