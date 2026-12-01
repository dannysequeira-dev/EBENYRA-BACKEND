package com.ebenyra.recoverycontrol;

import com.ebenyra.platform.core.Digests;
import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.util.HexFormat;
import org.springframework.context.ConfigurableApplicationContext;

/** The disposable PostgreSQL cluster of the control plane and the service that runs on it. */
final class ControlCluster {

    private static final String HOST = System.getenv().getOrDefault("EBENYRA_TEST_CONTROL_DB_HOST", "localhost");

    private static final String URL = "jdbc:postgresql://" + HOST + ":5432/db_recovery_control";

    /** Synthetic, local-only credentials. */
    static final String TRUST_OPERATOR = "synthetic-trust-operator-token";

    private ControlCluster() {}

    static Connection connect(String role) throws SQLException {
        return DriverManager.getConnection(URL, role, role.replace('_', '-') + "-synthetic");
    }

    /** Starting it applies the migration as the owner role. */
    static ConfigurableApplicationContext start(String environment, String technicalRoots, String financialRoots) {
        return RecoveryControlApplication.builder()
                .run(
                        "--server.port=0",
                        "--management.server.port=0",
                        "--logging.level.root=WARN",
                        "--spring.main.banner-mode=off",
                        "--spring.jmx.enabled=false",
                        "--EBENYRA_TRANSPORT_INSECURE_ALLOWED=true",
                        "--EBENYRA_DB_URL=" + URL,
                        "--EBENYRA_DB_APP_PASSWORD=control-app-synthetic",
                        "--EBENYRA_DB_OWNER_PASSWORD=control-owner-synthetic",
                        "--EBENYRA_CALLER_TRUST_OPERATOR_SHA256="
                                + HexFormat.of()
                                        .formatHex(Digests.sha256(TRUST_OPERATOR.getBytes(StandardCharsets.UTF_8))),
                        "--EBENYRA_RECOVERY_ENVIRONMENT=" + environment,
                        "--EBENYRA_RECOVERY_DEPLOYMENT=" + TrustFixtures.DEPLOYMENT,
                        "--EBENYRA_RECOVERY_TECHNICAL_ROOT_FINGERPRINTS=" + technicalRoots,
                        "--EBENYRA_RECOVERY_FINANCIAL_ROOT_FINGERPRINTS=" + financialRoots);
    }
}
