package com.ebenyra.recoverycontrol;

import com.ebenyra.common.domain.identity.Digests;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.ConfigurableApplicationContext;

/** The disposable PostgreSQL cluster of the control plane and the service that runs on it. */
final class ControlCluster {

    private static final String HOST = System.getenv().getOrDefault("EBENYRA_TEST_CONTROL_DB_HOST", "localhost");

    static final String DEFAULT_DATABASE = "db_recovery_control";

    /** Synthetic, local-only credentials. */
    static final String TRUST_OPERATOR = "synthetic-trust-operator-token";

    static final String BACKUP_REGISTRAR = "synthetic-backup-registrar-token";
    static final String BACKUP_VERIFIER = "synthetic-backup-verifier-token";
    static final String RECOVERY_OPERATOR = "synthetic-recovery-operator-token";
    static final String APPROVAL_SUBMITTER = "synthetic-approval-submitter-token";
    static final String REVOCATION_SUBMITTER = "synthetic-revocation-submitter-token";

    /** The lease and evidence credential of one financial service. */
    static String serviceToken(String service) {
        return "synthetic-recovery-" + service + "-token";
    }

    private ControlCluster() {}

    private static String url(String database) {
        return "jdbc:postgresql://" + HOST + ":5432/" + database;
    }

    static Connection connect(String role) throws SQLException {
        return connect(DEFAULT_DATABASE, role);
    }

    static Connection connect(String database, String role) throws SQLException {
        return DriverManager.getConnection(url(database), role, role.replace('_', '-') + "-synthetic");
    }

    /**
     * A database of its own, provisioned like the one of the cluster, so that a test class starts
     * without anything that another one registered.
     */
    static String fresh(String database) {
        try {
            try (Connection connection = connect("postgres", "control_admin");
                    Statement statement = connection.createStatement()) {
                statement.execute("DROP DATABASE IF EXISTS " + database + " WITH (FORCE)");
                statement.execute("CREATE DATABASE " + database + " OWNER control_owner");
                statement.execute("REVOKE CONNECT, TEMPORARY ON DATABASE " + database + " FROM PUBLIC");
                statement.execute(
                        "GRANT CONNECT ON DATABASE " + database + " TO control_app, control_backup, control_ro");
            }
            try (Connection connection = connect(database, "control_admin");
                    Statement statement = connection.createStatement()) {
                statement.execute("REVOKE ALL ON SCHEMA public FROM PUBLIC");
                statement.execute("GRANT USAGE, CREATE ON SCHEMA public TO control_owner");
                statement.execute("GRANT USAGE ON SCHEMA public TO control_app, control_backup, control_ro");
            }
            return database;
        } catch (SQLException e) {
            throw new IllegalStateException(e);
        }
    }

    /** Starting it applies the migrations as the owner role. */
    static ConfigurableApplicationContext start(String environment, String technicalRoots, String financialRoots) {
        return start(
                RecoveryControlApplication.builder(), DEFAULT_DATABASE, environment, technicalRoots, financialRoots);
    }

    static ConfigurableApplicationContext start(
            SpringApplicationBuilder builder,
            String database,
            String environment,
            String technicalRoots,
            String financialRoots,
            String... extra) {
        List<String> arguments = new ArrayList<>(List.of(
                "--server.port=0",
                "--management.server.port=0",
                "--logging.level.root=WARN",
                "--spring.main.banner-mode=off",
                "--spring.jmx.enabled=false",
                "--EBENYRA_TRANSPORT_INSECURE_ALLOWED=true",
                "--EBENYRA_DB_URL=" + url(database),
                "--EBENYRA_DB_APP_PASSWORD=control-app-synthetic",
                "--EBENYRA_DB_OWNER_PASSWORD=control-owner-synthetic",
                caller("TRUST_OPERATOR", TRUST_OPERATOR),
                caller("BACKUP_REGISTRAR", BACKUP_REGISTRAR),
                caller("BACKUP_VERIFIER", BACKUP_VERIFIER),
                caller("RECOVERY_OPERATOR", RECOVERY_OPERATOR),
                caller("APPROVAL_SUBMITTER", APPROVAL_SUBMITTER),
                caller("REVOCATION_SUBMITTER", REVOCATION_SUBMITTER),
                caller("RECOVERY_LEDGER", serviceToken("ledger")),
                caller("RECOVERY_WALLET", serviceToken("wallet")),
                caller("RECOVERY_TRANSACTIONS", serviceToken("transactions")),
                caller("RECOVERY_RECONCILIATION", serviceToken("reconciliation")),
                "--EBENYRA_RECOVERY_ENVIRONMENT=" + environment,
                "--EBENYRA_RECOVERY_DEPLOYMENT=" + TrustFixtures.DEPLOYMENT,
                "--EBENYRA_RECOVERY_TECHNICAL_ROOT_FINGERPRINTS=" + technicalRoots,
                "--EBENYRA_RECOVERY_FINANCIAL_ROOT_FINGERPRINTS=" + financialRoots));
        arguments.addAll(List.of(extra));
        return builder.run(arguments.toArray(String[]::new));
    }

    private static String caller(String name, String token) {
        return "--EBENYRA_CALLER_" + name + "_SHA256=" + Digests.sha256Hex(token);
    }
}
