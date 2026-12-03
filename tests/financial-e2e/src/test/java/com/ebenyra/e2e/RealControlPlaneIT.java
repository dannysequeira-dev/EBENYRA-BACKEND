package com.ebenyra.e2e;

import static org.assertj.core.api.Assertions.assertThat;

import com.ebenyra.e2e.Kernel.Response;
import com.ebenyra.platform.core.Digests;
import com.ebenyra.recoverycontrol.RecoveryControlApplication;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.context.ConfigurableApplicationContext;

/**
 * One authorized reopening against the real recovery control plane, not the stand-in. Every key is
 * generated when the test runs, by the same program that opens the sandbox, and none is stored in the
 * repository. The four financial services start in fresh databases, lease from the real control
 * plane, acknowledge its fence, and open only after two approvals that it verifies with the code of
 * production. The authorities and the evidence of the services are played by that program, as in the
 * sandbox; a real signing tool and real custody do not exist.
 */
class RealControlPlaneIT {

    private static final String DEPLOYMENT = "local-sandbox";
    private static final List<String> FINANCIAL = List.of("wallet", "ledger", "transactions", "reconciliation");
    private static final String CONTROL_HOST =
            System.getenv().getOrDefault("EBENYRA_TEST_CONTROL_DB_HOST", "localhost");
    private static final String CONTROL_DATABASE = "db_e2e_real_control";

    private static Path keys;
    private static String stateKey;
    private static String technicalRoots;
    private static String financialRoots;
    private static ConfigurableApplicationContext control;
    private static Kernel kernel;
    private static ConfigurableApplicationContext reconciliation;

    private static String token(String name) {
        return "synthetic-sandbox-" + name + "-token";
    }

    private static String caller(String name) {
        return "--EBENYRA_CALLER_" + name.replace('-', '_').toUpperCase() + "_SHA256=" + Digests.sha256Hex(token(name));
    }

    /** The program that opens the sandbox. It runs as a source file with the JDK of the test. */
    private static Path bootstrap() {
        return Path.of("")
                .toAbsolutePath()
                .resolve("../../scripts/recovery-bootstrap/RecoveryBootstrap.java")
                .normalize();
    }

    private static String run(String... arguments) throws IOException, InterruptedException {
        List<String> command = new ArrayList<>(List.of(
                Path.of(System.getProperty("java.home"), "bin", "java").toString(),
                bootstrap().toString()));
        command.addAll(List.of(arguments));
        Process process = new ProcessBuilder(command).redirectErrorStream(true).start();
        String output = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        assertThat(process.waitFor(300, TimeUnit.SECONDS)).as(output).isTrue();
        assertThat(process.exitValue()).as(output).isZero();
        return output;
    }

    private static String setting(String name) throws IOException {
        for (String line : Files.readAllLines(keys.resolve("recovery.env"))) {
            if (line.startsWith(name + "=")) {
                return line.substring(name.length() + 1);
            }
        }
        throw new IllegalStateException(name);
    }

    private static Connection administrator(String host, String database, String user, String password)
            throws SQLException {
        return DriverManager.getConnection("jdbc:postgresql://" + host + ":5432/" + database, user, password);
    }

    /** Databases of the control plane, as the provisioning script of the cluster creates them. */
    private static void freshControlDatabase() throws SQLException {
        try (Connection admin = administrator(CONTROL_HOST, "postgres", "control_admin", "control-admin-synthetic");
                Statement statement = admin.createStatement()) {
            statement.execute("DROP DATABASE IF EXISTS " + CONTROL_DATABASE + " WITH (FORCE)");
            statement.execute("CREATE DATABASE " + CONTROL_DATABASE + " OWNER control_owner");
            statement.execute("REVOKE CONNECT, TEMPORARY ON DATABASE " + CONTROL_DATABASE + " FROM PUBLIC");
            statement.execute("GRANT CONNECT ON DATABASE " + CONTROL_DATABASE + " TO control_app");
        }
        try (Connection admin =
                        administrator(CONTROL_HOST, CONTROL_DATABASE, "control_admin", "control-admin-synthetic");
                Statement statement = admin.createStatement()) {
            statement.execute("REVOKE ALL ON SCHEMA public FROM PUBLIC");
            statement.execute("GRANT USAGE, CREATE ON SCHEMA public TO control_owner");
            statement.execute("GRANT USAGE ON SCHEMA public TO control_app");
        }
    }

    private static ConfigurableApplicationContext startControl() {
        List<String> arguments = new ArrayList<>(List.of(
                "--server.port=0",
                "--management.server.port=0",
                "--logging.level.root=WARN",
                "--spring.main.banner-mode=off",
                "--spring.jmx.enabled=false",
                "--EBENYRA_TRANSPORT_INSECURE_ALLOWED=true",
                "--EBENYRA_DB_URL=jdbc:postgresql://" + CONTROL_HOST + ":5432/" + CONTROL_DATABASE,
                "--EBENYRA_DB_APP_PASSWORD=control-app-synthetic",
                "--EBENYRA_DB_OWNER_PASSWORD=control-owner-synthetic",
                "--EBENYRA_RECOVERY_ENVIRONMENT=sandbox",
                "--EBENYRA_RECOVERY_DEPLOYMENT=" + DEPLOYMENT,
                "--EBENYRA_RECOVERY_TECHNICAL_ROOT_FINGERPRINTS=" + technicalRoots,
                "--EBENYRA_RECOVERY_FINANCIAL_ROOT_FINGERPRINTS=" + financialRoots,
                "--EBENYRA_RECOVERY_STATE_KEY_FILE=" + keys.resolve("state.der"),
                // The shortest lease that the services refresh comfortably: a quiet period of ten seconds.
                "--EBENYRA_RECOVERY_LEASE_TTL=3s"));
        for (String name : List.of(
                "trust-operator",
                "backup-registrar",
                "backup-verifier",
                "recovery-operator",
                "approval-submitter",
                "revocation-submitter",
                "recovery-ledger",
                "recovery-wallet",
                "recovery-transactions",
                "recovery-reconciliation")) {
            arguments.add(caller(name));
        }
        return RecoveryControlApplication.builder().run(arguments.toArray(String[]::new));
    }

    /** The configuration that a service of the sandbox has: public keys and fingerprints only. */
    private static List<String> recoveryArguments(String service, String controlUrl) {
        return List.of(
                "--EBENYRA_RECOVERY_ENVIRONMENT=sandbox",
                "--EBENYRA_RECOVERY_DEPLOYMENT=" + DEPLOYMENT,
                "--EBENYRA_RECOVERY_CONTROL_URL=" + controlUrl,
                "--EBENYRA_RECOVERY_TOKEN=" + token("recovery-" + service),
                "--EBENYRA_RECOVERY_STATE_PUBLIC_KEY=" + stateKey,
                "--EBENYRA_RECOVERY_TECHNICAL_ROOT_FINGERPRINTS=" + technicalRoots,
                "--EBENYRA_RECOVERY_FINANCIAL_ROOT_FINGERPRINTS=" + financialRoots,
                "--ebenyra.fence.interval=300ms",
                "--ebenyra.fence.request-timeout=1s");
    }

    @BeforeAll
    static void startEverything() throws Exception {
        keys = Files.createTempDirectory("e2e-real-control-keys");
        run("keys", keys.toString());
        stateKey = setting("EBENYRA_RECOVERY_STATE_PUBLIC_KEY");
        technicalRoots = setting("EBENYRA_RECOVERY_TECHNICAL_ROOT_FINGERPRINTS");
        financialRoots = setting("EBENYRA_RECOVERY_FINANCIAL_ROOT_FINGERPRINTS");
        freshControlDatabase();
        control = startControl();
        String controlUrl = Kernel.url(control).toString();

        // Services start in databases that no earlier test has touched, at the epoch before any.
        FINANCIAL.forEach(Databases::fresh);
        Kernel.recoveryArguments = service -> recoveryArguments(service, controlUrl);
        Kernel.recoveryEpoch = () -> Long.parseLong(Databases.value("wallet", "SELECT epoch FROM recovery_gate"));
        kernel = new Kernel();
        reconciliation = kernel.startReconciliation();
    }

    @AfterAll
    static void stopEverything() throws Exception {
        try {
            reconciliation.close();
            kernel.close();
            control.close();
        } finally {
            Kernel.recoveryArguments = null;
            Kernel.recoveryEpoch = null;
            FINANCIAL.forEach(Databases::fresh);
            try (var files = Files.walk(keys)) {
                files.sorted(java.util.Comparator.reverseOrder())
                        .forEach(path -> path.toFile().delete());
            }
        }
    }

    private static String gate(String service) {
        return Databases.value(service, "SELECT concat(epoch, '|', phase) FROM recovery_gate");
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
        String output = run("open", keys.toString(), Kernel.url(control).toString());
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
