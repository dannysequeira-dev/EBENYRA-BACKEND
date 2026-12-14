package com.ebenyra.e2e;

import static com.ebenyra.e2e.Kernel.key;
import static com.ebenyra.e2e.Kernel.pending;
import static com.ebenyra.e2e.Kernel.succeeded;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.ebenyra.common.domain.identity.Digests;
import com.ebenyra.common.recoverytrust.CanonicalStatement;
import com.ebenyra.e2e.FaultProxy.Mode;
import com.ebenyra.e2e.Kernel.Balance;
import com.ebenyra.e2e.Kernel.Response;
import com.ebenyra.recoverycontrol.domain.BackupManifest;
import com.ebenyra.recoverycontrol.domain.ExpectedScopes;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyFactory;
import java.security.Signature;
import java.security.spec.PKCS8EncodedKeySpec;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.function.BooleanSupplier;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.context.ConfigurableApplicationContext;
import tools.jackson.databind.JsonNode;

/**
 * One disaster-recovery drill, from synthetic money to a reopened and re-verified financial kernel, against the real
 * recovery control plane and the real Wallet, Ledger, Transactions and Reconciliation services. Every key is generated
 * when the test runs and none is stored in the repository.
 *
 * <p>What is real: the control plane (its trust, checkpoint registration and verification, incident, fence, restore
 * declaration with scopes, run tickets, evidence, approvals and reopening, all with the code of production), the four
 * services over HTTP and their private databases, the reassertion, the recovery runs, the quarantine and the fence of
 * every service, and the money endpoints that the drill calls.
 *
 * <p>One incident, one checkpoint. The only checkpoint is the one that holds an unfinished deposit (the Ledger had
 * journaled it and the credit had not reached the Wallet). Transactions is restored to it, and the drill takes that
 * checkpoint all the way: the reassertion resolves the pending deposit from what the owners hold, read only, while
 * every service stays fenced (intake keeps answering 503 and recovery creates no operation); the recovery run, the
 * quarantine of what Transactions forgot, the dual-authority reopening and a routine run after it follow; and the
 * final reads show that the ledger equals the wallet plus its holds, that recovery changed no balance beyond what the
 * Wallet had already applied, and that every deposit has one journal, one movement and exactly one terminal outcome.
 * There is no second incident and no later checkpoint to select: ADR-024 makes the original checkpoint recoverable.
 *
 * <p>What is a stand-in, and is not evidence of more than it is:
 *
 * <ul>
 *   <li>The two authorities and the two roots are the bootstrap program of the sandbox, with file keys that it
 *       generates. There is no signing tool and no custody. The test calls its steps one at a time, so each approval is
 *       a statement that the real control plane verifies, signed by a key that only that step loads.
 *   <li>The backup job and the independent verifier are the Java port in {@link DrillBackup}, because the scripts of
 *       {@code scripts/dr} call {@code docker compose exec}. Their registration and verification are the real control
 *       plane's. The table fingerprint is not byte identical to the one of the scripts.
 *   <li>The protection guard (responsible gambling and know your customer) of Transactions is the synthetic guard of
 *       this module, as in every test here.
 *   <li>The restore is a drop and a restore of one database with the helpers of this module, as the other restore
 *       tests do it, and not a run of {@code restore-coordinated.sh}.
 *   <li>The lift of a quarantine (ADR-021) is attempted in step 11 and refused for what it really is: the original
 *       finding persists in this incident. The lift that succeeds is step 15, in a later incident that restores
 *       nothing, after the client retried the forgotten deposit; its authorities are the sandbox bootstrap program with
 *       file keys, not people, and {@code QuarantineLiftEndToEndIT} covers the refusals around it.
 * </ul>
 */
class FullRecoveryScenarioIT {

    private static final System.Logger LOG = System.getLogger("drill");
    private static final String CONTROL = "/v1/recovery-control";
    private static final String OPERATOR = RealControlPlane.token("recovery-operator");
    private static final String EPOCH_HEADER = "Ebenyra-Recovery-Epoch";

    private static RealControlPlane real;
    private static Kernel kernel;
    private static ConfigurableApplicationContext reconciliation;
    private static URI control;
    private static final List<String> OBSERVED = new ArrayList<>();

    @BeforeAll
    static void openTheSandbox() throws Exception {
        real = RealControlPlane.start();
        kernel = real.kernel;
        control = Kernel.url(real.control);
        reconciliation = kernel.startReconciliation();
        RealControlPlane.run("open", real.keys(), control.toString());
        for (String service : RealControlPlane.FINANCIAL) {
            Kernel.await(() -> RealControlPlane.gate(service), gate -> gate.equals("1|OPEN"));
        }
    }

    @AfterAll
    static void closeEverything() throws Exception {
        try {
            DrillBackup.discard();
            for (String database : DrillBackup.ORDER) {
                Databases.discardKept(database, "cp1");
            }
            OBSERVED.forEach(line -> LOG.log(System.Logger.Level.WARNING, "DRILL-EVIDENCE " + line));
            if (reconciliation != null) {
                reconciliation.close();
            }
        } finally {
            real.close();
        }
    }

    // ---- helpers ----

    private static void observe(String what) {
        OBSERVED.add(what);
        LOG.log(System.Logger.Level.WARNING, "DRILL-STEP " + what);
    }

    private static void eventually(String what, int seconds, BooleanSupplier condition) throws InterruptedException {
        Instant deadline = Instant.now().plusSeconds(seconds);
        while (!condition.getAsBoolean()) {
            assertThat(Instant.now()).as("timed out waiting for " + what).isBefore(deadline);
            Thread.sleep(500);
        }
    }

    private static Response operate(String path, Object body) {
        return kernel.post(control, OPERATOR, CONTROL + path, body, Map.of());
    }

    private static Response as(String token, String path, Object body) {
        return kernel.post(control, token, CONTROL + path, body, Map.of());
    }

    private static String state(String field) {
        return kernel.get(control, OPERATOR, CONTROL + "/state").text(field);
    }

    private static void refused(Response response, int status, String code) {
        assertThat(response.status()).as(response.body().toString()).isEqualTo(status);
        assertThat(response.text("code")).as(response.body().toString()).isEqualTo(code);
    }

    private static void advance(UUID incident, String phase) throws InterruptedException {
        eventually(
                "the incident moves to " + phase,
                180,
                () -> operate("/incidents/" + incident + "/phase", Map.of("phase", phase))
                                .status()
                        == 200);
    }

    private static void awaitGates(String gate) throws InterruptedException {
        for (String service : RealControlPlane.FINANCIAL) {
            eventually(
                    "the gate of " + service + " is " + gate,
                    120,
                    () -> RealControlPlane.gate(service).equals(gate));
        }
    }

    /** Reconciliation reads Transactions at the address it was started with, so it starts again after Transactions. */
    private static void restartReconciliation() {
        reconciliation.close();
        reconciliation = kernel.startReconciliation();
    }

    private static Response reassert(UUID incident) {
        return Kernel.await(
                () -> kernel.post(
                        kernel.transactionsUri(),
                        Kernel.RESTORE_ALL_OPERATOR,
                        "/v1/money/restore/reassertions",
                        Map.of("incidentId", incident)),
                answer -> answer.status() != 503);
    }

    /** The terminal facts of an operation in the outbox of Transactions: exactly one when it ended once. */
    private static long terminalFacts(UUID operation) {
        return kernel.count(
                "transactions",
                "SELECT count(*) FROM outbox_event WHERE aggregate_id = ?"
                        + " AND event_type IN ('MoneyOperationCommitted', 'MoneyOperationRejected')",
                operation);
    }

    private static Response recoveryRun(UUID incident, UUID tenant, UUID book, long checkpoint) {
        return kernel.post(
                Kernel.url(reconciliation),
                Kernel.OPERATIONS,
                "/v1/reconciliation/recovery-runs",
                Map.of("tenantId", tenant, "bookId", book, "incidentId", incident, "checkpointSequence", checkpoint));
    }

    private static String scope(UUID tenant, UUID book) {
        return tenant + "." + book;
    }

    /** What Transactions would state for a quarantine, with its credential at the control plane. */
    private static Response stateAsTransactions(
            UUID incident, long epoch, String finding, UUID subject, UUID operation, String intent, String scope) {
        CanonicalStatement quarantine = new CanonicalStatement(
                "ebenyra-recovery-quarantine/2",
                List.of(
                        new CanonicalStatement.Field("incident", incident.toString()),
                        new CanonicalStatement.Field("epoch", Long.toString(epoch)),
                        new CanonicalStatement.Field("category", "OPERATION"),
                        new CanonicalStatement.Field("subject", subject.toString()),
                        new CanonicalStatement.Field("expected-operation", operation.toString()),
                        new CanonicalStatement.Field("intent-hash", intent),
                        new CanonicalStatement.Field("finding-id", finding),
                        new CanonicalStatement.Field("scope", scope)));
        return as(
                RealControlPlane.token("recovery-transactions"),
                "/incidents/" + incident + "/evidence",
                Map.of("statement", Base64.getEncoder().encodeToString(quarantine.bytes())));
    }

    /** A run/3 statement as Reconciliation would send it, for a ticket that the caller chooses. */
    private static Response stateRunAsReconciliation(
            UUID incident, long epoch, long checkpoint, String scope, long ticket) {
        CanonicalStatement run = new CanonicalStatement(
                "ebenyra-recovery-run/3",
                List.of(
                        new CanonicalStatement.Field("incident", incident.toString()),
                        new CanonicalStatement.Field("epoch", Long.toString(epoch)),
                        new CanonicalStatement.Field("scope", scope),
                        new CanonicalStatement.Field("run-id", "stale-run-" + ticket),
                        new CanonicalStatement.Field("mode", "RECOVERY"),
                        new CanonicalStatement.Field("checkpoint-sequence", Long.toString(checkpoint)),
                        new CanonicalStatement.Field("status", "PASSED"),
                        new CanonicalStatement.Field("run-digest", Digests.sha256Hex("stale-run-" + ticket)),
                        new CanonicalStatement.Field("run-sequence", Long.toString(ticket)),
                        new CanonicalStatement.Field("consistent", "0"),
                        new CanonicalStatement.Field("in-flight", "0"),
                        new CanonicalStatement.Field("uncertain", "0"),
                        new CanonicalStatement.Field("inconclusive", "0"),
                        new CanonicalStatement.Field("discrepant", "0"),
                        new CanonicalStatement.Field("orphans", "0"),
                        new CanonicalStatement.Field("finding-count", "0"),
                        // The scope has no unfinished operation, and a run/3 states that it read none. A run/2 states
                        // nothing of them and never counts for an incident with a declared restore (ADR-024).
                        new CanonicalStatement.Field("pending-operations", "0"),
                        new CanonicalStatement.Field("pending-operations-digest", Digests.sha256Hex(""))));
        return as(
                RealControlPlane.token("recovery-reconciliation"),
                "/incidents/" + incident + "/evidence",
                Map.of("statement", Base64.getEncoder().encodeToString(run.bytes())));
    }

    private Path work(String name) {
        return Path.of(real.keys(), "work", name);
    }

    private String signApproval(String role, String binding, String file) throws Exception {
        Files.writeString(work("binding"), binding);
        RealControlPlane.run("sign-approval", real.keys(), role);
        String approval = Files.readString(work("approval-" + role));
        Files.writeString(work(file), approval);
        return approval;
    }

    /** The technical key signs a statement that claims to be the financial authority's. */
    private String technicalKeyAsFinancial(String technicalApproval) throws Exception {
        JsonNode approval = kernel.json.readTree(technicalApproval);
        String statement =
                new String(Base64.getDecoder().decode(approval.get("statement").asString()), StandardCharsets.UTF_8);
        String forged = statement
                .replace("role=TECHNICAL", "role=FINANCIAL")
                .replace("principal=technical-principal", "principal=financial-principal")
                .replace("subject=technical-subject", "subject=financial-subject")
                .replace("key-id=technical-key", "key-id=financial-key")
                .replaceAll(
                        "nonce=[0-9a-f]+",
                        "nonce="
                                + Digests.sha256Hex(UUID.randomUUID().toString())
                                        .substring(0, 32));
        byte[] bytes = forged.getBytes(StandardCharsets.UTF_8);
        Signature signature = Signature.getInstance("Ed25519");
        signature.initSign(KeyFactory.getInstance("Ed25519")
                .generatePrivate(new PKCS8EncodedKeySpec(
                        Files.readAllBytes(Path.of(real.keys(), "authorities", "technical", "key.der")))));
        signature.update(bytes);
        return kernel.json.writeValueAsString(Map.of(
                "statement", Base64.getEncoder().encodeToString(bytes),
                "signature", Base64.getEncoder().encodeToString(signature.sign())));
    }

    private Response submitApproval(UUID incident, String approval) {
        return kernel.post(
                control,
                RealControlPlane.token("approval-submitter"),
                CONTROL + "/incidents/" + incident + "/approvals",
                approval,
                Map.of());
    }

    // ---- the drill ----

    @Test
    void aSyntheticDisasterIsRecoveredAndTheFinancialInvariantsStillHold() throws Exception {
        // ===== 1. Real financial work through the real endpoints =====
        UUID walletA = kernel.fundedWallet("100.00");
        UUID walletB = kernel.fundedWallet("50.00");
        // A second scope with real rows in all three owner databases, so that the manifest has two scopes to state.
        UUID walletOtherScope = kernel.fundedWalletInOtherScope("10.00");
        assertThat(Databases.value(
                        "wallet", "SELECT count(*) FROM wallet_movement WHERE wallet_id = ?", walletOtherScope))
                .isEqualTo("1");
        UUID reservation = kernel.reserved(walletA, "40.00");
        assertThat(kernel.balance(walletA)).isEqualTo(new Balance("60.00", "40.00"));
        // An unfinished operation: the Ledger journaled the deposit and the credit never reached the Wallet.
        kernel.walletLink.inject(Mode.NOT_DELIVERED, "/credits");
        UUID unfinished = pending(kernel.deposit(walletB, "20.00", key())).id("operationId");
        assertThat(kernel.journalsFor(unfinished)).isOne();
        assertThat(kernel.movementsFor(unfinished)).isZero();
        assertThat(kernel.balance(walletB)).isEqualTo(new Balance("50.00", "0.00"));
        observe("1 work: A 60.00/40.00 held, B 50.00 with a pending deposit of 20.00 (journaled, not credited)");

        // ===== 2. The coordinated backup of the four databases, owners before Transactions =====
        DrillBackup.Taken backup = DrillBackup.take("drill-backup-job");
        assertThat(backup.manifest().consistency().ownerOperationsCovered()).isTrue();
        assertThat(backup.manifest().databases())
                .extracting(database -> database.gateEpoch())
                .containsOnly(1L);
        // The third format: the scopes that the restored copies of the three owner dumps hold, here the two real ones.
        String scopeOne = scope(kernel.tenant, kernel.book);
        String scopeTwo = scope(kernel.otherTenant, kernel.otherBook);
        List<String> bothScopes = List.of(scopeOne, scopeTwo).stream().sorted().toList();
        assertThat(backup.manifest().format()).isEqualTo("ebenyra-backup/3");
        assertThat(backup.manifest().expected().orElseThrow().scopes()).containsExactlyElementsOf(bothScopes);
        assertThat(backup.manifest().expected().orElseThrow().sources())
                .extracting(ExpectedScopes.Source::name, ExpectedScopes.Source::count)
                .containsExactly(
                        org.assertj.core.groups.Tuple.tuple("ledger", 2L),
                        org.assertj.core.groups.Tuple.tuple("wallet", 2L),
                        org.assertj.core.groups.Tuple.tuple("transactions", 2L));

        // ===== 3. Checkpoint registration and its independent verification =====
        String registrar = RealControlPlane.token("backup-registrar");
        String verifier = RealControlPlane.token("backup-verifier");
        String registrations = "/checkpoints/registrations";
        String text = backup.manifest().canonical();
        // A manifest that is not the one canonical encoding is refused, whatever it says.
        refused(
                as(registrar, registrations, Map.of("manifest", encode(text.replace("\"format\":", "\"format\": ")))),
                400,
                "MALFORMED_MANIFEST");
        // A manifest that names another dump than the one on the server: the control plane reads no dump and keeps it
        // pending, and the independent restore refuses it before anything is attested.
        BackupManifest genuine = backup.manifest();
        // A scope list that disagrees with its own digest or counts is refused at registration, and nothing is kept.
        String statedScopes = genuine.canonical();
        refused(
                as(registrar, registrations, Map.of("manifest", encode(statedScopes.replace(scopeTwo, scopeOne)))),
                400,
                "MALFORMED_MANIFEST");
        // A forged list that is consistent in itself (one scope removed, with its counts and digests): the control
        // plane
        // reads no dump and keeps it pending, and the independent verifier recomputes the scopes from its own restored
        // copies and refuses it before anything is attested. The same for a scope that is added.
        for (List<String> forgedScopes :
                List.of(List.of(scopeOne), List.of(scopeOne, scopeTwo, scope(UUID.randomUUID(), UUID.randomUUID())))) {
            List<String> sorted = forgedScopes.stream().sorted().toList();
            String forgedDigest = ExpectedScopes.digestOf(sorted);
            BackupManifest forgedSet = new BackupManifest(
                    genuine.environment(),
                    genuine.deployment(),
                    genuine.createdBy(),
                    genuine.dumpOrder(),
                    genuine.databases(),
                    genuine.consistency(),
                    genuine.verificationReportDigest(),
                    new ExpectedScopes(
                            ExpectedScopes.DERIVATION,
                            ExpectedScopes.SOURCES.stream()
                                    .map(name -> new ExpectedScopes.Source(name, sorted.size(), forgedDigest))
                                    .toList(),
                            sorted,
                            forgedDigest));
            assertThat(as(registrar, registrations, Map.of("manifest", encode(forgedSet.canonical())))
                            .text("state"))
                    .isEqualTo("PENDING");
            assertThatThrownBy(() -> DrillBackup.verify(forgedSet))
                    .isInstanceOf(IllegalStateException.class)
                    .hasMessageContaining("are not the expectedScopes that the manifest states");
        }
        List<BackupManifest.Database> altered = new ArrayList<>(genuine.databases());
        BackupManifest.Database head = altered.getFirst();
        altered.set(
                0,
                new BackupManifest.Database(
                        head.name(),
                        head.file(),
                        "0".repeat(64),
                        head.flyway(),
                        head.gateEpoch(),
                        head.gatePhase(),
                        head.watermark(),
                        head.walLsnBefore(),
                        head.walLsnAfter(),
                        head.tableFingerprint()));
        BackupManifest tampered = new BackupManifest(
                genuine.environment(),
                genuine.deployment(),
                genuine.createdBy(),
                genuine.dumpOrder(),
                altered,
                genuine.consistency(),
                genuine.verificationReportDigest(),
                genuine.expectedScopes());
        assertThat(as(registrar, registrations, Map.of("manifest", encode(tampered.canonical())))
                        .text("state"))
                .isEqualTo("PENDING");
        assertThatThrownBy(() -> DrillBackup.verify(tampered))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("does not match the digest in the manifest");
        // The genuine set: registered, verified by restoring it independently, and given a checkpoint sequence.
        assertThat(as(registrar, registrations, Map.of("manifest", encode(text)))
                        .text("state"))
                .isEqualTo("PENDING");
        String report = DrillBackup.verify(backup.manifest());
        assertThat(report).isEqualTo(backup.manifest().verificationReportDigest());
        String digest = backup.manifest().digest();
        // The registrar cannot attest, and an attestation of another report is refused.
        assertThat(as(
                                registrar,
                                registrations + "/" + digest + "/verification",
                                Map.of("verificationReportDigest", report, "outcome", "VERIFIED"))
                        .status())
                .isEqualTo(403);
        refused(
                as(
                        verifier,
                        registrations + "/" + digest + "/verification",
                        Map.of("verificationReportDigest", "0".repeat(64), "outcome", "VERIFIED")),
                409,
                "VERIFICATION_MISMATCH");
        Response registered = as(
                verifier,
                registrations + "/" + digest + "/verification",
                Map.of("verificationReportDigest", report, "outcome", "VERIFIED"));
        assertThat(registered.status()).as(registered.body().toString()).isEqualTo(200);
        assertThat(registered.text("state")).isEqualTo("REGISTERED");
        long checkpoint = Long.parseLong(registered.text("checkpointSequence"));
        assertThat(checkpoint).isPositive();
        for (String database : DrillBackup.ORDER) {
            Databases.keepDump(database, "cp1");
        }
        observe("2-3 checkpoint " + checkpoint + " (with an unfinished operation) registered, independently"
                + " verified, manifest " + digest);

        // The unfinished deposit completes after the checkpoint: the Wallet applies the credit that the checkpointed
        // Transactions does not know of. There is no later checkpoint, and the recovery below does not need one.
        kernel.walletLink.heal();
        kernel.awaitStatus(Kernel.CASHIER, unfinished, "SUCCEEDED");
        assertThat(kernel.movementsFor(unfinished)).isOne();
        // Work after the checkpoint: a deposit that a restore of Transactions makes it forget.
        String depositKey = key();
        UUID forgotten = succeeded(kernel.deposit(walletA, "25.00", depositKey)).id("operationId");
        String intent = Databases.value("ledger", "SELECT intent_hash FROM journal WHERE operation_id = ?", forgotten);
        Balance balanceA = kernel.balance(walletA);
        Balance balanceB = kernel.balance(walletB);
        assertThat(balanceA).isEqualTo(new Balance("85.00", "40.00"));
        assertThat(balanceB).isEqualTo(new Balance("70.00", "0.00"));

        // ===== 4. Incident one: an unauthorized caller is refused, the operator opens it =====
        long openEpoch = Long.parseLong(state("epoch"));
        UUID incident = UUID.randomUUID();
        Map<String, String> initiation = Map.of(
                "incidentId", incident.toString(), "reason", "full recovery drill, a checkpoint with unfinished work");
        assertThat(kernel.post(control, null, CONTROL + "/incidents", initiation, Map.of())
                        .status())
                .isIn(401, 403);
        assertThat(as(RealControlPlane.token("recovery-reconciliation"), "/incidents", initiation)
                        .status())
                .isEqualTo(403);
        assertThat(as(registrar, "/incidents", initiation).status()).isEqualTo(403);
        assertThat(as(RealControlPlane.token("approval-submitter"), "/incidents", initiation)
                        .status())
                .isEqualTo(403);
        assertThat(state("epoch")).isEqualTo(Long.toString(openEpoch));
        assertThat(operate("/incidents", initiation).status()).isEqualTo(200);
        // The signing steps of the bootstrap program read the incident that they sign for.
        Files.writeString(work("incident"), incident.toString());
        long epoch = Long.parseLong(state("epoch"));
        assertThat(epoch).isEqualTo(openEpoch + 1);
        observe("4 incident " + incident + " opened by the operator only, epoch " + epoch);

        // ===== 5. Fencing: every service answers fenced =====
        eventually(
                "the services acknowledge a fenced gate",
                180,
                () -> state("phase").equals("FENCED"));
        awaitGates(epoch + "|FENCED");
        Response fencedDeposit = kernel.deposit(walletB, "1.00", key());
        assertThat(fencedDeposit.status()).as(fencedDeposit.body().toString()).isEqualTo(503);
        assertThat(fencedDeposit.text("code")).isEqualTo("RECOVERY_IN_PROGRESS");
        Response fencedReservation = kernel.reserve(Kernel.CASINO, walletB, "CASINO", "1.00", key());
        assertThat(fencedReservation.status()).isEqualTo(503);
        Response fencedWallet = kernel.post(
                Kernel.url(kernel.wallet),
                Kernel.PLAYER_ACCOUNT,
                "/internal/v1/wallets",
                kernel.body("playerRef", UUID.randomUUID(), "currency", "XTS"));
        assertThat(fencedWallet.status()).isEqualTo(503);
        assertThat(fencedWallet.text("code")).isEqualTo("RECOVERY_IN_PROGRESS");
        Response fencedHold = kernel.post(
                Kernel.url(kernel.wallet),
                Kernel.TRANSACTIONS,
                "/internal/v1/wallets/" + walletB + "/holds",
                kernel.body(
                        "commandKey",
                        "fenced-" + UUID.randomUUID(),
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
                Map.of(EPOCH_HEADER, Long.toString(epoch)));
        assertThat(fencedHold.status()).as(fencedHold.body().toString()).isEqualTo(503);
        Response fencedLedger = kernel.post(
                Kernel.url(kernel.ledger),
                Kernel.TRANSACTIONS,
                "/internal/v1/journals/" + UUID.randomUUID() + "/reversal",
                kernel.body(
                        "postingKey",
                        "fenced-" + UUID.randomUUID(),
                        "operationId",
                        UUID.randomUUID(),
                        "intentHash",
                        Kernel.SYNTHETIC_INTENT),
                Map.of(EPOCH_HEADER, Long.toString(epoch)));
        assertThat(fencedLedger.status()).as(fencedLedger.body().toString()).isEqualTo(503);
        // A recovery run while the incident is not reconciling gets no ticket: it is FAILED, states nothing and
        // never
        // counts (a recorded run of Reconciliation, not an error of the request).
        Response earlyRun = recoveryRun(incident, kernel.tenant, kernel.book, checkpoint);
        assertThat(earlyRun.status()).as(earlyRun.body().toString()).isEqualTo(200);
        assertThat(earlyRun.body().get("run").get("status").asString()).isEqualTo("FAILED");
        assertThat(earlyRun.text("evidenceReceipt")).isEqualTo("NO_TICKET");
        assertThat(earlyRun.body().get("evidenceKept").asBoolean()).isFalse();
        observe("5 fenced: Transactions " + fencedDeposit.text("code") + ", Wallet " + fencedWallet.text("code")
                + ", hold " + fencedHold.status() + ", Ledger " + fencedLedger.status()
                + ", early recovery run FAILED " + earlyRun.text("evidenceReceipt"));

        // ===== 6. Restoration of Transactions to the checkpoint =====
        // The restore is declared before it is made. The operator lists only the first scope: the manifest of the
        // checkpoint states both, so a declaration cannot make the second one optional.
        Response declared = operate(
                "/incidents/" + incident + "/restore-declaration",
                Map.of(
                        "checkpointSequence",
                        checkpoint,
                        "restoredServices",
                        List.of("transactions"),
                        "scopes",
                        List.of(scopeOne)));
        assertThat(declared.status()).as(declared.body().toString()).isEqualTo(200);
        Response view = kernel.get(control, OPERATOR, CONTROL + "/incidents/" + incident);
        assertThat(view.text("scopeBasis")).isEqualTo("MANIFEST");
        assertThat(view.body()
                        .get("expectedScopes")
                        .valueStream()
                        .map(node -> node.asString())
                        .toList())
                .containsExactlyElementsOf(bothScopes);
        // Only Transactions is restored: the Wallet and the Ledger survive with whatever scopes they hold now, which no
        // manifest states. The coverage is therefore not verified from the manifest, and says what it is.
        assertThat(view.text("scopeCoverage")).isEqualTo("DECLARED_ONLY");
        // A declaration of other scopes is refused once it is made.
        refused(
                operate(
                        "/incidents/" + incident + "/restore-declaration",
                        Map.of(
                                "checkpointSequence",
                                checkpoint,
                                "restoredServices",
                                List.of("transactions"),
                                "scopes",
                                List.of(scopeOne, scopeTwo))),
                409,
                "RECOVERY_PHASE_BLOCKED");
        reconciliation.close();
        kernel.transactions.close();
        Databases.restoreKept("transactions", "cp1");
        kernel.startTransactions();
        reconciliation = kernel.startReconciliation();
        assertThat(kernel.count("transactions", "SELECT count(*) FROM money_operation WHERE id = ?", forgotten))
                .isZero();
        assertThat(kernel.journalsFor(forgotten)).isOne();
        assertThat(kernel.movementsFor(forgotten)).isOne();
        observe("6 Transactions restored to checkpoint " + checkpoint + "; owners hold deposit " + forgotten);

        // The operation that was unfinished at the checkpoint is pending again in the restored Transactions, and the
        // owners hold what Transactions lost its record of: the journal, and the credit that the Wallet applied
        // after the checkpoint. This is the ORIGINAL checkpoint, recovered; no later checkpoint exists to fall back on.
        assertThat(kernel.count(
                        "transactions",
                        "SELECT count(*) FROM money_operation WHERE id = ? AND status = 'PENDING'"
                                + " AND step = 'WALLET_CREDIT'",
                        unfinished))
                .isOne();
        assertThat(terminalFacts(unfinished)).isZero();
        long operationsAtRestore = kernel.count("transactions", "SELECT count(*) FROM money_operation");

        // ===== 7. Reassertion: the unfinished deposit is resolved while fenced; an interrupted pass resumes =====
        advance(incident, "REASSERTING");
        awaitGates(epoch + "|REASSERTING");
        // Unauthorized callers cannot reassert or quarantine, with or without a credential.
        Response noCredential = kernel.post(
                kernel.transactionsUri(),
                null,
                "/v1/money/restore/reassertions",
                Map.of("incidentId", incident),
                Map.of(EPOCH_HEADER, Long.toString(epoch)));
        assertThat(noCredential.status()).isEqualTo(401);
        Response cashier = kernel.post(
                kernel.transactionsUri(),
                Kernel.CASHIER,
                "/v1/money/restore/reassertions",
                Map.of("incidentId", incident),
                Map.of(EPOCH_HEADER, Long.toString(epoch)));
        assertThat(cashier.status()).isEqualTo(403);
        Response cashierQuarantine = kernel.post(
                kernel.transactionsUri(),
                Kernel.CASHIER,
                "/v1/money/restore/quarantine",
                kernel.body("incidentId", incident, "findings", List.of()),
                Map.of(EPOCH_HEADER, Long.toString(epoch)));
        assertThat(cashierQuarantine.status()).isEqualTo(403);
        // A reassertion of another incident is refused before anything is written.
        Response wrongIncident = Kernel.await(
                () -> kernel.post(
                        kernel.transactionsUri(),
                        Kernel.RESTORE_ALL_OPERATOR,
                        "/v1/money/restore/reassertions",
                        Map.of("incidentId", UUID.randomUUID())),
                answer -> answer.status() != 503);
        assertThat(wrongIncident.status()).as(wrongIncident.body().toString()).isEqualTo(409);
        assertThat(wrongIncident.text("code")).isEqualTo("INCIDENT_MISMATCH");

        // Failure injection: the owner does not answer the credits, then Transactions restarts in the middle.
        kernel.walletLink.inject(Mode.NOT_DELIVERED, "/credits");
        Response first = reassert(incident);
        assertThat(first.status()).as(first.body().toString()).isEqualTo(200);
        assertThat(first.body().get("settled").asBoolean()).isFalse();
        assertThat(first.body().get("retrying").asLong()).isPositive();
        assertThat(first.body().get("escalations").asInt()).isZero();
        // The pending deposit was finished in this very pass, although no credit could be delivered: resolving it
        // sends nothing to an owner, it reads what the owners hold.
        assertThat(kernel.count(
                        "transactions",
                        "SELECT count(*) FROM money_operation WHERE id = ? AND status = 'SUCCEEDED' AND step = 'DONE'",
                        unfinished))
                .isOne();
        kernel.walletLink.heal();
        kernel.transactions.close();
        reconciliation.close();
        kernel.startTransactions();
        reconciliation = kernel.startReconciliation();
        Response second = reassert(incident);
        assertThat(second.status()).as(second.body().toString()).isEqualTo(200);
        assertThat(second.body().get("settled").asBoolean()).isTrue();
        assertThat(second.body().get("evidenceKept").asBoolean()).isTrue();
        assertThat(second.body().get("unfinishedAfter").asLong()).isZero();
        long passes = first.body().get("passes").asLong()
                + second.body().get("passes").asLong();
        assertThat(kernel.count("transactions", "SELECT max(pass) FROM restore_pass WHERE incident_id = ?", incident))
                .isEqualTo(passes);
        // A retry after it settled changes nothing and settles again.
        Response retried = reassert(incident);
        assertThat(retried.status()).as(retried.body().toString()).isEqualTo(200);
        assertThat(retried.body().get("settled").asBoolean()).isTrue();
        assertThat(retried.body().get("inventoryCount").asLong()).isZero();
        assertThat(kernel.balance(walletA)).isEqualTo(balanceA);
        assertThat(kernel.balance(walletB)).isEqualTo(balanceB);
        // Exactly one terminal outcome for the deposit that was unfinished, resolved as a lost acknowledgment.
        assertThat(terminalFacts(unfinished)).isOne();
        assertThat(kernel.count(
                        "transactions",
                        "SELECT count(*) FROM outbox_event WHERE aggregate_id = ?"
                                + " AND event_type = 'MoneyOperationCommitted'",
                        unfinished))
                .isOne();
        assertThat(kernel.count(
                        "transactions",
                        "SELECT count(*) FROM restore_operation WHERE operation_id = ? AND class = 'CONFIRMED'"
                                + " AND action = 'FINISHED' AND step_before = 'WALLET_CREDIT' AND step_after = 'DONE'",
                        unfinished))
                .isOne();
        assertThat(kernel.count(
                        "transactions", "SELECT count(*) FROM recovery_escalation WHERE operation_id = ?", unfinished))
                .isZero();
        assertThat(kernel.journalsFor(unfinished)).isOne();
        assertThat(kernel.movementsFor(unfinished)).isOne();
        // The kernel stayed fenced throughout: intake is refused and recovery created no operation.
        assertThat(Databases.value("transactions", "SELECT phase FROM recovery_gate"))
                .isEqualTo("REASSERTING");
        Response fencedAgain = kernel.deposit(walletB, "1.00", key());
        assertThat(fencedAgain.status()).as(fencedAgain.body().toString()).isEqualTo(503);
        assertThat(fencedAgain.text("code")).isEqualTo("RECOVERY_IN_PROGRESS");
        assertThat(kernel.count("transactions", "SELECT count(*) FROM money_operation"))
                .isEqualTo(operationsAtRestore);
        observe("7 reassertion of the original checkpoint: first pass retrying="
                + first.body().get("retrying").asLong() + ", the unfinished deposit finished as CONFIRMED while fenced,"
                + " resumed after a restart of Transactions and settled, a retry settled again; intake stayed 503");

        // ===== 8. Recovery runs for every declared scope, tickets, concurrency and a stale run =====
        advance(incident, "RECONCILING");
        // Wait until the services hold a lease of the new phase.
        Thread.sleep(2_000);
        Response ticket = Kernel.await(
                () -> as(
                        RealControlPlane.token("recovery-reconciliation"),
                        "/incidents/" + incident + "/runs",
                        Map.of("tenantId", kernel.tenant.toString(), "bookId", kernel.book.toString())),
                answer -> answer.status() != 409 || !"RECOVERY_PHASE_BLOCKED".equals(answer.text("code")));
        assertThat(ticket.status()).as(ticket.body().toString()).isEqualTo(200);
        long staleTicket = Long.parseLong(ticket.text("runSequence"));
        // An unauthorized caller gets no ticket and starts no run.
        assertThat(as(
                                RealControlPlane.token("recovery-transactions"),
                                "/incidents/" + incident + "/runs",
                                Map.of("tenantId", kernel.tenant.toString(), "bookId", kernel.book.toString()))
                        .status())
                .isEqualTo(403);
        Response unauthorizedRun = kernel.post(
                Kernel.url(reconciliation),
                Kernel.CASHIER,
                "/v1/reconciliation/recovery-runs",
                Map.of(
                        "tenantId",
                        kernel.tenant,
                        "bookId",
                        kernel.book,
                        "incidentId",
                        incident,
                        "checkpointSequence",
                        checkpoint));
        assertThat(unauthorizedRun.status()).isIn(401, 403);

        // The first run is held while it reads the Wallet, and a second run for the same scope is refused.
        FaultProxy.Hold hold = kernel.walletLink.holdBeforeDelivery("/internal/v1/wallets");
        CompletableFuture<Response> firstRun =
                CompletableFuture.supplyAsync(() -> recoveryRun(incident, kernel.tenant, kernel.book, checkpoint));
        hold.awaitArrival();
        Response concurrent = recoveryRun(incident, kernel.tenant, kernel.book, checkpoint);
        refused(concurrent, 409, "RECOVERY_RUN_IN_PROGRESS");
        hold.release();
        Response run = firstRun.join();
        assertThat(run.status()).as(run.body().toString()).isEqualTo(200);
        assertThat(run.body().get("run").get("status").asString())
                .as(run.body().toString() + " unfinished="
                        + kernel.operation(Kernel.CASHIER, unfinished).body())
                .isEqualTo("DISCREPANCIES");
        assertThat(run.body().get("evidenceKept").asBoolean())
                .as(run.body().toString())
                .isTrue();
        // The earlier ticket belongs to no run. A statement that holds it is superseded by the run that was kept.
        refused(stateRunAsReconciliation(incident, epoch, checkpoint, scopeOne, staleTicket), 409, "RUN_SUPERSEDED");

        // The second scope was never listed by the operator, but the manifest states it: the incident is not eligible
        // while only the first one was run.
        refused(
                operate("/incidents/" + incident + "/phase", Map.of("phase", "AWAITING_AUTHORIZATION")),
                409,
                "SCOPE_NOT_EXAMINED");
        // The second scope holds real rows of its own (checked before the checkpoint), and its run has its own ticket.
        Response otherScope = recoveryRun(incident, kernel.otherTenant, kernel.otherBook, checkpoint);
        assertThat(otherScope.status()).as(otherScope.body().toString()).isEqualTo(200);
        assertThat(otherScope.body().get("run").get("status").asString()).isEqualTo("PASSED");
        assertThat(otherScope.body().get("evidenceKept").asBoolean()).isTrue();
        observe("8 runs: scope one DISCREPANCIES (second concurrent run RECOVERY_RUN_IN_PROGRESS, stale ticket "
                + staleTicket + " RUN_SUPERSEDED), scope two PASSED");

        // ===== 9. The discrepancy =====
        List<JsonNode> findings = kernel.get(
                        Kernel.url(reconciliation),
                        Kernel.OPERATIONS,
                        "/v1/reconciliation/discrepancies" + kernel.scopeQuery() + "&limit=500")
                .body()
                .get("discrepancies")
                .valueStream()
                .filter(node -> run.body()
                        .get("run")
                        .get("runId")
                        .asString()
                        .equals(node.get("runId").asString()))
                .toList();
        List<String> kinds = findings.stream()
                .map(node ->
                        node.get("walletId").asString() + " " + node.get("kind").asString())
                .toList();
        List<JsonNode> unknown = findings.stream()
                .filter(node -> walletA.toString().equals(node.get("walletId").asString()))
                .filter(node -> node.get("kind").asString().equals("UNKNOWN_OPERATION"))
                .toList();
        assertThat(unknown).as(kinds.toString()).isNotEmpty();
        assertThat(findings).as(kinds.toString()).hasSameSizeAs(unknown);
        unknown.forEach(node -> assertThat(node.get("quarantineProposal").asString())
                .isEqualTo("OPERATION:" + forgotten + ":" + forgotten + ":" + intent));
        String findingId = unknown.getFirst().get("discrepancyId").asString();
        observe("9 findings: " + kinds);

        // ===== 10. Quarantine exactly as proposed =====
        // The incident cannot be frozen while a finding is not quarantined.
        refused(
                operate("/incidents/" + incident + "/phase", Map.of("phase", "AWAITING_AUTHORIZATION")),
                409,
                "EVIDENCE_INCOMPLETE");
        // A quarantine that is not the proposal, and one for another scope, are refused.
        refused(
                stateAsTransactions(incident, epoch, findingId, forgotten, forgotten, "b".repeat(64), scopeOne),
                409,
                "QUARANTINE_MISMATCH");
        refused(
                stateAsTransactions(incident, epoch, findingId, forgotten, forgotten, intent, "other.scope"),
                409,
                "QUARANTINE_MISMATCH");
        List<Map<String, Object>> wrongFinding = List.of(Map.<String, Object>of(
                "findingId", findingId,
                "category", "OPERATION",
                "subject", forgotten,
                "expectedOperation", forgotten,
                "intentHash", "b".repeat(64)));
        Response mismatched = kernel.post(
                kernel.transactionsUri(),
                Kernel.RESTORE_OPERATOR,
                "/v1/money/restore/quarantine",
                kernel.body("incidentId", incident, "findings", wrongFinding));
        refused(mismatched, 409, "QUARANTINE_NOT_KEPT");
        List<Map<String, Object>> proposed = unknown.stream()
                .map(node -> Map.<String, Object>of(
                        "findingId", node.get("discrepancyId").asString(),
                        "category", "OPERATION",
                        "subject", forgotten,
                        "expectedOperation", forgotten,
                        "intentHash", intent))
                .toList();
        Response otherScopeQuarantine = kernel.post(
                kernel.transactionsUri(),
                Kernel.RESTORE_OPERATOR,
                "/v1/money/restore/quarantine",
                Map.of(
                        "tenantId",
                        kernel.otherTenant,
                        "bookId",
                        kernel.otherBook,
                        "incidentId",
                        incident,
                        "findings",
                        proposed));
        assertThat(otherScopeQuarantine.status())
                .as(otherScopeQuarantine.body().toString())
                .isGreaterThanOrEqualTo(400);
        assertThat(kernel.count(
                        "transactions", "SELECT count(*) FROM recovery_quarantine WHERE finding_id = ?", findingId))
                .isZero();
        Response quarantined = kernel.post(
                kernel.transactionsUri(),
                Kernel.RESTORE_OPERATOR,
                "/v1/money/restore/quarantine",
                kernel.body("incidentId", incident, "findings", proposed));
        assertThat(quarantined.status()).as(quarantined.body().toString()).isEqualTo(200);
        assertThat(quarantined.body().get("evidenceKept").asBoolean()).isTrue();
        assertThat(kernel.count(
                        "transactions", "SELECT count(*) FROM recovery_quarantine WHERE finding_id = ?", findingId))
                .isOne();
        assertThat(kernel.balance(walletA)).isEqualTo(balanceA);
        observe("10 quarantine of " + proposed.size() + " finding(s) kept, applied and stated applied; refusals:"
                + " mismatched intent (control plane and Transactions), other scope (control plane and Transactions)");

        // ===== 11. Lift of a quarantine (ADR-021): attempted for real, and what really happens =====
        // The quarantined operation is a deposit that Transactions forgot. It cannot complete in this incident: intake
        // is closed until the reopening, so the original finding persists and the newest run of its scope is still
        // DISCREPANCIES. The real control plane therefore has no basis for a lift and refuses to build the request, and
        // nothing is recorded anywhere. The lift that succeeds needs an operation that completed by its recorded
        // intent in an earlier reopening and a later incident that reconciles: step 15 below.
        long liftsBefore = kernel.count("transactions", "SELECT count(*) FROM quarantine_lift");
        refused(operate("/incidents/" + incident + "/lifts/" + findingId, Map.of()), 409, "LIFT_BASIS_NOT_PASSED");
        // Nobody else may ask for it, and the status of the quarantine stays ACTIVE.
        assertThat(as(
                                RealControlPlane.token("approval-submitter"),
                                "/incidents/" + incident + "/lifts/" + findingId,
                                Map.of())
                        .status())
                .isEqualTo(403);
        assertThat(kernel.count("transactions", "SELECT count(*) FROM quarantine_lift"))
                .isEqualTo(liftsBefore)
                .isZero();
        assertThat(kernel.count(
                        "transactions", "SELECT count(*) FROM recovery_quarantine WHERE finding_id = ?", findingId))
                .isOne();
        // The expected operation is not in Transactions (a restore made it forget it), so no scope can be established
        // and
        // nobody reads the status through the API; the row and the absence of a lift are read from the database above.
        assertThat(kernel.get(
                                kernel.transactionsUri(),
                                Kernel.LIFT_OPERATOR,
                                "/v1/money/restore/quarantines/" + findingId + kernel.scopeQuery())
                        .status())
                .isEqualTo(404);
        assertThat(kernel.balance(walletA)).isEqualTo(balanceA);
        observe(
                "11 lift of a quarantine: attempted for real. The control plane refused it (LIFT_BASIS_NOT_PASSED) because"
                        + " the newest run of the scope is DISCREPANCIES: the forgotten deposit cannot complete while intake is"
                        + " closed, so the original finding persists. No lift was recorded, the quarantine stays ACTIVE and no"
                        + " balance moved. The lift that succeeds is step 15");

        // ===== 12. Dual-authority reopening =====
        Response awaiting = operate("/incidents/" + incident + "/phase", Map.of("phase", "AWAITING_AUTHORIZATION"));
        assertThat(awaiting.status()).as(awaiting.body().toString()).isEqualTo(200);
        // Nothing opens without approvals, and the services stay fenced.
        Response premature = operate("/incidents/" + incident + "/reopen", Map.of());
        assertThat(premature.status()).as(premature.body().toString()).isGreaterThanOrEqualTo(400);
        assertThat(kernel.deposit(walletB, "1.00", key()).status()).isEqualTo(503);
        // The evidence is frozen here, and its binding is what an authority would sign. A run that begins afterwards
        // changes it: Reconciliation asks for another ticket of the empty scope, which unfreezes the incident at once
        // (a ticket is a run that is not kept yet, and the incident is not eligible while it stands). The run that
        // holds the ticket is stated with the credential of Reconciliation, and the evidence is frozen again with
        // another digest.
        RealControlPlane.run("binding", real.keys(), control.toString());
        String staleBinding = Files.readString(work("binding"));
        long spareTicket = Long.parseLong(as(
                        RealControlPlane.token("recovery-reconciliation"),
                        "/incidents/" + incident + "/runs",
                        Map.of("tenantId", kernel.otherTenant.toString(), "bookId", kernel.otherBook.toString()))
                .text("runSequence"));
        assertThat(state("phase")).isEqualTo("RECONCILING");
        refused(
                operate("/incidents/" + incident + "/phase", Map.of("phase", "AWAITING_AUTHORIZATION")),
                409,
                "EVIDENCE_INCOMPLETE");
        Response changed = stateRunAsReconciliation(incident, epoch, checkpoint, scopeTwo, spareTicket);
        assertThat(changed.status()).as(changed.body().toString()).isEqualTo(200);
        assertThat(state("phase")).isEqualTo("RECONCILING");
        advance(incident, "AWAITING_AUTHORIZATION");
        RealControlPlane.run("binding", real.keys(), control.toString());
        String binding = Files.readString(work("binding"));
        assertThat(binding).isNotEqualTo(staleBinding);
        // The authorities sign a document that states the expected scopes and how they were established.
        assertThat(binding)
                .contains("scopes=" + scopeOne)
                .contains("expected-scopes=" + String.join(",", bothScopes))
                .contains("coverage=DECLARED_ONLY");
        String technical = signApproval("technical", binding, "approval-technical-1");
        String technicalAgain = signApproval("technical", binding, "approval-technical-2");
        String financial = signApproval("financial", binding, "approval-financial-1");
        String stale = signApproval("financial", staleBinding, "approval-financial-stale");
        String forged = technicalKeyAsFinancial(technical);

        // An approval over a stale evidence digest, and one that the technical key signs as the financial authority.
        Response staleDigest = submitApproval(incident, stale);
        refused(staleDigest, 403, "RECOVERY_AUTHORIZATION_INVALID");
        Response sameKey = submitApproval(incident, forged);
        refused(sameKey, 403, "RECOVERY_AUTHORIZATION_INVALID");
        // An unauthorized caller cannot submit an approval.
        assertThat(kernel.post(
                                control,
                                RealControlPlane.token("recovery-reconciliation"),
                                CONTROL + "/incidents/" + incident + "/approvals",
                                technical,
                                Map.of())
                        .status())
                .isEqualTo(403);

        // One valid technical approval; its replay, and a second technical approval, are refused.
        Response keptTechnical = submitApproval(incident, technical);
        assertThat(keptTechnical.status()).as(keptTechnical.body().toString()).isEqualTo(200);
        refused(submitApproval(incident, technical), 409, "APPROVAL_REPLAYED");
        refused(submitApproval(incident, technicalAgain), 409, "APPROVAL_ALREADY_PENDING");
        // One approval is not enough: the reopening is refused and money stays refused.
        Response oneOfTwo = operate("/incidents/" + incident + "/reopen", Map.of());
        assertThat(oneOfTwo.status()).as(oneOfTwo.body().toString()).isGreaterThanOrEqualTo(400);
        assertThat(kernel.deposit(walletB, "1.00", key()).status()).isEqualTo(503);
        assertThat(state("intake")).isEqualTo("false");

        // The financial approval completes the two, and a replay is still refused. Then the reopening works.
        Response keptFinancial = submitApproval(incident, financial);
        assertThat(keptFinancial.status()).as(keptFinancial.body().toString()).isEqualTo(200);
        refused(submitApproval(incident, financial), 409, "APPROVAL_REPLAYED");
        assertThat(as(RealControlPlane.token("approval-submitter"), "/incidents/" + incident + "/reopen", Map.of())
                        .status())
                .isEqualTo(403);
        Response reopened = operate("/incidents/" + incident + "/reopen", Map.of());
        assertThat(reopened.status()).as(reopened.body().toString()).isEqualTo(200);
        awaitGates(epoch + "|OPEN");
        eventually("intake opens", 120, () -> state("intake").equals("true"));
        observe("12 reopened in epoch " + epoch
                + " after two distinct approvals; refused: stale digest, technical key as"
                + " financial, replay, second technical, one of two, premature, wrong credential");

        // The reopening resolved nothing and applied nothing: the unfinished deposit is still the one outcome that the
        // reassertion gave it, and no saga ran it again.
        assertThat(kernel.operation(Kernel.CASHIER, unfinished).text("status")).isEqualTo("SUCCEEDED");
        assertThat(terminalFacts(unfinished)).isOne();
        // Money works again, and nothing was changed by the quarantine or the reopening.
        assertThat(kernel.balance(walletA)).isEqualTo(balanceA);
        assertThat(kernel.balance(walletB)).isEqualTo(balanceB);
        UUID walletC = kernel.openWallet();
        Kernel.await(() -> kernel.deposit(walletC, "5.00", key()).status(), status -> status == 200);
        assertThat(kernel.balance(walletC)).isEqualTo(new Balance("5.00", "0.00"));

        // ===== 13. A reconciliation after the recovery =====
        Response after =
                kernel.post(Kernel.url(reconciliation), Kernel.OPERATIONS, "/v1/reconciliation/runs", kernel.body());
        assertThat(after.status()).as(after.body().toString()).isEqualTo(200);
        List<String> afterKinds = kernel.get(
                        Kernel.url(reconciliation),
                        Kernel.OPERATIONS,
                        "/v1/reconciliation/discrepancies" + kernel.scopeQuery() + "&limit=500")
                .body()
                .get("discrepancies")
                .valueStream()
                .map(node ->
                        node.get("walletId").asString() + " " + node.get("kind").asString())
                .toList();
        observe("13 post-recovery routine run: " + after.text("status") + ", " + after.body()
                + "; discrepancies listed over all runs: " + afterKinds);
        // What really happens: the quarantined operation is no longer a finding of a routine run, and the run passes.
        assertThat(after.text("status"))
                .as(after.body().toString() + afterKinds)
                .isEqualTo("PASSED");
        assertThat(after.body().get("discrepant").asInt()).isZero();
        assertThat(after.body().get("walletsChecked").asInt()).isEqualTo(3);

        // ===== 14. The final financial invariants, from real reads =====
        for (UUID wallet : List.of(walletA, walletB, walletC)) {
            kernel.assertReconciled(wallet);
        }
        // The quarantine and the reopening did not unfreeze the wallet that the run froze: only the governed release of
        // the Wallet does, and it was not used. The frozen wallet takes no new stake.
        assertThat(kernel.count(
                        "wallet", "SELECT count(*) FROM wallet_account WHERE id = ? AND status = 'FROZEN'", walletA))
                .isOne();
        Response frozenStake = kernel.reserve(Kernel.CASINO, walletA, "CASINO", "1.00", key());
        assertThat(frozenStake.text("reason")).as(frozenStake.body().toString()).isEqualTo("WALLET_BLOCKED");
        assertThat(kernel.balance(walletA)).isEqualTo(balanceA);
        observe("14 wallet A stays FROZEN after the reopening; a new stake on it is " + frozenStake.text("status") + " "
                + frozenStake.text("reason"));
        assertThat(kernel.ledgerPosition(walletA)).isEqualTo("125.00");
        assertThat(kernel.ledgerPosition(walletB)).isEqualTo("70.00");
        assertThat(kernel.ledgerPosition(walletC)).isEqualTo("5.00");
        assertThat(kernel.balance(walletA)).isEqualTo(balanceA);
        assertThat(kernel.balance(walletB)).isEqualTo(balanceB);
        // Every deposit moved money once: 100 + 25 + 50 + 20 + 5.
        assertThat(kernel.journalsFor(forgotten)).isOne();
        assertThat(kernel.movementsFor(forgotten)).isOne();
        assertThat(kernel.journalsFor(unfinished)).isOne();
        assertThat(terminalFacts(unfinished)).isOne();
        assertThat(kernel.count(
                        "transactions",
                        "SELECT count(*) FROM restore_operation WHERE operation_id = ? AND class = 'CONFIRMED'",
                        unfinished))
                .isOne();
        assertThat(kernel.operation(Kernel.CASHIER, unfinished).text("status")).isEqualTo("SUCCEEDED");
        assertThat(kernel.movementsFor(unfinished)).isOne();
        assertThat(kernel.count(
                        "wallet", "SELECT count(*) FROM fund_hold WHERE hold_id = ? AND state = 'ACTIVE'", reservation))
                .isOne();
        assertThat(kernel.count(
                        "transactions",
                        "SELECT count(*) FROM reservation WHERE reservation_id = ? AND state = 'RESERVED'",
                        reservation))
                .isOne();
        observe(
                "14 invariants: ledger A 125.00 = wallet 85.00 + 40.00 held, B 70.00, C 5.00; each deposit has one journal"
                        + " and one movement; the hold is ACTIVE; balances unchanged by quarantine and reopening");

        // ===== 15. The lift that succeeds (ADR-021), in a later incident that restores nothing =====
        // The client retries the forgotten deposit with exactly the recorded intent, so the operation completes by it
        // (the Wallet and the Ledger answer with what they hold; a credit is not refused to a frozen wallet). A later
        // incident reconciles, its recovery run of the scope passes, and the two authorities lift the quarantine of
        // step 10 through the real control plane and the real Transactions.
        LaterIncident later = new LaterIncident(real, () -> reconciliation);
        Response retriedDeposit =
                Kernel.await(() -> kernel.deposit(walletA, "25.00", depositKey), answer -> answer.status() != 503);
        assertThat(retriedDeposit.status()).as(retriedDeposit.body().toString()).isEqualTo(200);
        assertThat(retriedDeposit.text("status"))
                .as(retriedDeposit.body().toString())
                .isEqualTo("SUCCEEDED");
        assertThat(retriedDeposit.id("operationId")).isEqualTo(forgotten);
        assertThat(kernel.balance(walletA)).isEqualTo(balanceA);
        assertThat(kernel.ledgerPosition(walletA)).isEqualTo("125.00");
        assertThat(kernel.journalsFor(forgotten)).isOne();
        assertThat(kernel.movementsFor(forgotten)).isOne();

        UUID later1 = later.reconciling("drill: a later incident reconciles after the quarantined deposit completed");
        long laterEpoch = Long.parseLong(state("epoch"));
        Response laterRun = later.recoveryRun(later1);
        assertThat(laterRun.status()).as(laterRun.body().toString()).isEqualTo(200);
        assertThat(laterRun.body().get("run").get("status").asString())
                .as(laterRun.body().toString())
                .isEqualTo("PASSED");
        // The manifest states the second scope too, so the later incident is not eligible until it has a run as well.
        Response laterOtherScope = recoveryRun(later1, kernel.otherTenant, kernel.otherBook, 0);
        assertThat(laterOtherScope.status())
                .as(laterOtherScope.body().toString())
                .isEqualTo(200);
        assertThat(laterOtherScope.body().get("run").get("status").asString())
                .as(laterOtherScope.body().toString())
                .isEqualTo("PASSED");

        long operationsBefore = kernel.count("transactions", "SELECT count(*) FROM money_operation");
        long reservationsBefore = kernel.count("transactions", "SELECT count(*) FROM reservation");
        long holdsBefore = kernel.count("wallet", "SELECT count(*) FROM fund_hold WHERE wallet_id = ?", walletA);
        String quarantineRow = "SELECT concat_ws(' ', finding_id, incident_id, epoch, category, subject,"
                + " expected_operation_id, intent_hash) FROM recovery_quarantine WHERE finding_id = ?";
        String quarantineBefore = Databases.value("transactions", quarantineRow, findingId);

        Response proof = later.authorizedLift(later1, findingId);
        Response lifted = later.applyLift(later1, findingId, proof);
        assertThat(lifted.status()).as(lifted.body().toString()).isEqualTo(200);
        assertThat(lifted.body().get("recorded").asBoolean()).isTrue();
        assertThat(kernel.get(
                                kernel.transactionsUri(),
                                Kernel.LIFT_OPERATOR,
                                "/v1/money/restore/quarantines/" + findingId + kernel.scopeQuery())
                        .text("status"))
                .isEqualTo("LIFTED");
        // Another tenant and book learns nothing.
        assertThat(kernel.get(
                                kernel.transactionsUri(),
                                Kernel.LIFT_OPERATOR,
                                "/v1/money/restore/quarantines/" + findingId + "?tenantId=" + kernel.otherTenant
                                        + "&bookId=" + kernel.otherBook)
                        .status())
                .isEqualTo(404);
        assertThat(Databases.value(
                        "transactions",
                        "SELECT concat_ws(' ', lift_incident_id, lift_epoch, disposition, scope)"
                                + " FROM quarantine_lift WHERE finding_id = ?",
                        findingId))
                .isEqualTo(later1 + " " + laterEpoch + " ORIGINAL_INTENT_RESOLVED " + scopeOne);

        // The lift moved nothing and decided nothing: the quarantine row, the balances, the hold, the freeze and the
        // operations are what they were, and the guard still refuses another payload under the key.
        assertThat(Databases.value("transactions", quarantineRow, findingId)).isEqualTo(quarantineBefore);
        assertThat(kernel.balance(walletA)).isEqualTo(balanceA);
        assertThat(kernel.ledgerPosition(walletA)).isEqualTo("125.00");
        assertThat(kernel.count(
                        "wallet", "SELECT count(*) FROM wallet_account WHERE id = ? AND status = 'FROZEN'", walletA))
                .isOne();
        assertThat(kernel.count("wallet", "SELECT count(*) FROM fund_hold WHERE wallet_id = ?", walletA))
                .isEqualTo(holdsBefore);
        assertThat(kernel.count("transactions", "SELECT count(*) FROM money_operation"))
                .isEqualTo(operationsBefore);
        assertThat(kernel.count("transactions", "SELECT count(*) FROM reservation"))
                .isEqualTo(reservationsBefore);
        Response anotherPayload = kernel.deposit(walletA, "26.00", depositKey);
        assertThat(anotherPayload.status()).as(anotherPayload.body().toString()).isGreaterThanOrEqualTo(400);
        assertThat(anotherPayload.text("code"))
                .as(anotherPayload.body().toString())
                .isEqualTo("IDEMPOTENCY_CONFLICT");

        // The control plane kept that the lift was applied, so the later incident is frozen and reopened.
        later.advance(later1, "AWAITING_AUTHORIZATION");
        later.reopen(later1);
        for (UUID wallet : List.of(walletA, walletB, walletC)) {
            kernel.assertReconciled(wallet);
        }
        assertThat(kernel.balance(walletA)).isEqualTo(balanceA);
        assertThat(kernel.balance(walletB)).isEqualTo(balanceB);
        observe("15 lift: the forgotten deposit completed by its recorded intent, the later incident " + later1
                + " reconciled (run PASSED), the two authorities lifted the quarantine of finding " + findingId
                + ", Transactions recorded it as LIFTED; the quarantine row, balances, hold, freeze and operation counts"
                + " are unchanged, the key still refuses another payload, and the later incident reopened");
    }

    private static String encode(String text) {
        return Base64.getEncoder().encodeToString(text.getBytes(StandardCharsets.UTF_8));
    }
}
