package com.ebenyra.e2e;

import static org.assertj.core.api.Assertions.assertThat;

import com.ebenyra.common.domain.identity.Digests;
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
import java.util.concurrent.TimeUnit;
import org.springframework.context.ConfigurableApplicationContext;

/**
 * The real recovery control plane, with the four financial services leasing from it. Every key is generated when a test
 * runs, by the program that opens the sandbox, and none is stored in the repository. The authorities and the
 * evidence of the services are played by that program, as in the sandbox; a real signing tool and real custody do
 * not exist.
 */
final class RealControlPlane implements AutoCloseable {

    static final String DEPLOYMENT = "local-sandbox";
    static final List<String> FINANCIAL = List.of("wallet", "ledger", "transactions", "reconciliation");
    static final String CONTROL_HOST = System.getenv().getOrDefault("EBENYRA_TEST_CONTROL_DB_HOST", "localhost");
    private static final String CONTROL_DATABASE = "db_e2e_real_control";

    private final Path keys;
    final ConfigurableApplicationContext control;
    final Kernel kernel;

    private RealControlPlane(Path keys, ConfigurableApplicationContext control, Kernel kernel) {
        this.keys = keys;
        this.control = control;
        this.kernel = kernel;
    }

    String keys() {
        return keys.toString();
    }

    String url() {
        return Kernel.url(control).toString();
    }

    static String token(String name) {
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

    static String run(String... arguments) throws IOException, InterruptedException {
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

    static String setting(Path keys, String name) throws IOException {
        for (String line : Files.readAllLines(keys.resolve("public/recovery.env"))) {
            if (line.startsWith(name + "=")) {
                return line.substring(name.length() + 1);
            }
        }
        throw new IllegalStateException(name);
    }

    static Connection administrator(String host, String database, String user, String password) throws SQLException {
        return DriverManager.getConnection("jdbc:postgresql://" + host + ":5432/" + database, user, password);
    }

    /** Databases of the control plane, as the provisioning script of the cluster creates them. */
    static void freshControlDatabase() throws SQLException {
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

    static String url(ConfigurableApplicationContext control) {
        return Kernel.url(control).toString();
    }

    /** The control plane with the settings of the sandbox and, after them, the given ones (none may repeat one of those). */
    static ConfigurableApplicationContext startControl(
            Path keys, String technicalRoots, String financialRoots, String... additional) {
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
                "--EBENYRA_RECOVERY_STATE_KEY_FILE=" + keys.resolve("state/state.der"),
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
        arguments.addAll(List.of(additional));
        return RecoveryControlApplication.builder().run(arguments.toArray(String[]::new));
    }

    /** The configuration that a service of the sandbox has: public keys and fingerprints only. */
    private static List<String> recoveryArguments(
            String service, String controlUrl, String stateKey, String technicalRoots, String financialRoots) {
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

    /** Starts the control plane and the wallet, the ledger and Transactions, in databases that nothing has touched. */
    static RealControlPlane start() throws Exception {
        Path keys = Files.createTempDirectory("e2e-real-control-keys");
        run("keys", keys.toString());
        String stateKey = setting(keys, "EBENYRA_RECOVERY_STATE_PUBLIC_KEY");
        String technicalRoots = setting(keys, "EBENYRA_RECOVERY_TECHNICAL_ROOT_FINGERPRINTS");
        String financialRoots = setting(keys, "EBENYRA_RECOVERY_FINANCIAL_ROOT_FINGERPRINTS");
        freshControlDatabase();
        ConfigurableApplicationContext control = startControl(keys, technicalRoots, financialRoots);
        String controlUrl = Kernel.url(control).toString();

        // Services start in databases that no earlier test has touched, at the epoch before any.
        FINANCIAL.forEach(Databases::fresh);
        Kernel.recoveryArguments =
                service -> recoveryArguments(service, controlUrl, stateKey, technicalRoots, financialRoots);
        Kernel.recoveryEpoch = () -> Long.parseLong(Databases.value("wallet", "SELECT epoch FROM recovery_gate"));
        return new RealControlPlane(keys, control, new Kernel());
    }

    @Override
    public void close() throws IOException {
        try {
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

    static String gate(String service) {
        return Databases.value(service, "SELECT concat(epoch, '|', phase) FROM recovery_gate");
    }
}
