package com.ebenyra.e2e;

import com.ebenyra.common.domain.identity.Digests;
import com.ebenyra.recoverycontrol.domain.BackupManifest;
import com.ebenyra.recoverycontrol.domain.ExpectedScopes;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.TreeSet;

/**
 * A coordinated backup and its independent verification, written in Java over the dump helpers of this module. It
 * follows {@code scripts/dr/backup-coordinated.sh} and {@code scripts/dr/verify-backup.sh}: owners are dumped before
 * Transactions, every fact of the manifest is read from a scratch copy that is restored from the dump, and the verifier
 * restores the dumps again in scratch databases of its own and recomputes the report. The shell scripts themselves
 * cannot run here, because they call {@code docker compose exec}; the table fingerprint of this class is computed from
 * the same queries but is not byte identical to the one of the script, so the two are never compared.
 */
final class DrillBackup {

    /** Owners before Transactions. */
    static final List<String> ORDER = List.of("ledger", "wallet", "transactions", "reconciliation");

    private DrillBackup() {}

    /** What a restored copy shows. */
    record Facts(String flyway, long epoch, String phase, long watermark, String file, String tables) {

        String line(String database) {
            return database + " flyway=" + flyway + " gate=" + epoch + " " + phase + " watermark=" + watermark
                    + " file=" + file + " tables=" + tables;
        }
    }

    /** A manifest with the report that its digest names, and the dumps that it describes (left on the server). */
    record Taken(BackupManifest manifest, String report) {}

    private static String sha256(byte[] bytes) {
        return Digests.sha256Hex(bytes);
    }

    private static String sha256(String text) {
        return Digests.sha256Hex(text);
    }

    /** Restores the dump of a service into a scratch database and reads every fact of the manifest from the copy. */
    private static Facts read(String service, String scratch) {
        Databases.restoreScratch(service, scratch);
        String flyway = Databases.scratchRows(
                        scratch, "SELECT max(version::int) FROM flyway_schema_history WHERE success")
                .getFirst();
        String gate = Databases.scratchRows(scratch, "SELECT epoch || '|' || phase FROM recovery_gate")
                .getFirst();
        long watermark = Long.parseLong(Databases.scratchRows(scratch, "SELECT last_value FROM recovery_watermark")
                .getFirst());
        return new Facts(
                flyway,
                Long.parseLong(gate.substring(0, gate.indexOf('|'))),
                gate.substring(gate.indexOf('|') + 1),
                watermark,
                sha256(Databases.dumpBytes(service)),
                fingerprint(scratch));
    }

    /** The rows of every table, the functions, the triggers, the privileges and the sequence positions of a copy. */
    private static String fingerprint(String scratch) {
        List<String> lines = new ArrayList<>();
        for (String table : Databases.scratchRows(
                scratch, "SELECT tablename FROM pg_tables WHERE schemaname = 'public' ORDER BY 1")) {
            lines.addAll(Databases.scratchRows(
                    scratch,
                    "SELECT '" + table
                            + "', count(*), coalesce(md5(string_agg(md5(t::text), '' ORDER BY md5(t::text))),"
                            + " '-') FROM \"" + table + "\" t"));
        }
        lines.addAll(Databases.scratchRows(
                scratch,
                "SELECT 'functions', count(*), coalesce(md5(string_agg(pg_get_functiondef(p.oid), ''"
                        + " ORDER BY p.proname, p.oid::regprocedure::text)), '-') FROM pg_proc p"
                        + " WHERE p.pronamespace = 'public'::regnamespace AND p.prokind = 'f'"));
        lines.addAll(Databases.scratchRows(
                scratch,
                "SELECT 'triggers', count(*), coalesce(md5(string_agg(pg_get_triggerdef(t.oid), ''"
                        + " ORDER BY t.tgrelid::regclass::text, t.tgname)), '-') FROM pg_trigger t"
                        + " JOIN pg_class c ON c.oid = t.tgrelid WHERE NOT t.tgisinternal"
                        + " AND c.relnamespace = 'public'::regnamespace"));
        lines.addAll(Databases.scratchRows(
                scratch,
                "SELECT 'privileges', count(*), coalesce(md5(string_agg(c.relname || ':' || coalesce(c.relacl::text, ''),"
                        + " '' ORDER BY c.relname)), '-') FROM pg_class c WHERE c.relnamespace = 'public'::regnamespace"
                        + " AND c.relkind IN ('r', 'S')"));
        lines.addAll(Databases.scratchRows(
                scratch,
                "SELECT 'sequences', count(*), coalesce(md5(string_agg(sequencename || ':'"
                        + " || coalesce(last_value::text, '-'), '' ORDER BY sequencename)), '-') FROM pg_sequences"
                        + " WHERE schemaname = 'public'"));
        return sha256(String.join("\n", lines) + "\n");
    }

    private static TreeSet<String> ids(String scratch, String sql) {
        return new TreeSet<>(Databases.scratchRows(scratch, sql));
    }

    private static String digestOf(TreeSet<String> ids) {
        return sha256(ids.stream().map(id -> id + "\n").reduce("", String::concat));
    }

    /** The consistency lines of the report, and the manifest's consistency, read from the copies of one prefix. */
    private static BackupManifest.Consistency consistency(String prefix, List<String> report) {
        TreeSet<String> owners = ids(prefix + "_ledger", "SELECT DISTINCT operation_id FROM journal");
        owners.addAll(ids(prefix + "_wallet", "SELECT DISTINCT operation_id FROM operation_claim"));
        TreeSet<String> known = ids(prefix + "_transactions", "SELECT id FROM money_operation");
        TreeSet<String> recordedLedger = ids(
                prefix + "_transactions",
                "SELECT DISTINCT o.id FROM money_operation o JOIN step_receipt r ON r.operation_id = o.id"
                        + " WHERE r.step IN ('LEDGER_POST', 'LEDGER_REVERSE')");
        TreeSet<String> uncovered = new TreeSet<>(owners);
        uncovered.removeAll(known);
        TreeSet<String> obligations = new TreeSet<>(recordedLedger);
        obligations.removeAll(ids(prefix + "_ledger", "SELECT DISTINCT operation_id FROM journal"));
        report.add("owner operations not in the Transactions dump: " + uncovered.size());
        report.add("recorded ledger steps without a journal in the Ledger dump: " + obligations.size());
        return new BackupManifest.Consistency(
                "owners-before-transactions", uncovered.isEmpty(), obligations.size(), digestOf(obligations));
    }

    /**
     * The statement of a source in {@code scripts/dr/scopes.sql}: the very file that the shell scripts read, found from
     * the working directory upwards. The scripts and this class share it, so they cannot disagree on what a scope is.
     */
    static String scopeQuery(String source) {
        Path dir = Path.of("").toAbsolutePath();
        while (dir != null && !Files.exists(dir.resolve("scripts/dr/scopes.sql"))) {
            dir = dir.getParent();
        }
        if (dir == null) {
            throw new IllegalStateException(
                    "scripts/dr/scopes.sql was not found above " + Path.of("").toAbsolutePath());
        }
        try {
            StringBuilder query = new StringBuilder();
            boolean inSection = false;
            for (String line : Files.readAllLines(dir.resolve("scripts/dr/scopes.sql"))) {
                if (line.startsWith("-- scope-source: ")) {
                    inSection = line.substring("-- scope-source: ".length()).equals(source);
                } else if (inSection) {
                    query.append(line).append('\n');
                }
            }
            return query.toString();
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    /** The scopes of the copies of one prefix, derived as {@code distinct-tenant-book/1} says, and their report lines. */
    static ExpectedScopes scopes(String prefix) {
        List<ExpectedScopes.Source> sources = new ArrayList<>();
        TreeSet<String> union = new TreeSet<>();
        for (String source : ExpectedScopes.SOURCES) {
            TreeSet<String> own = new TreeSet<>(Databases.scratchRows(prefix + "_" + source, scopeQuery(source)));
            sources.add(new ExpectedScopes.Source(source, own.size(), ExpectedScopes.digestOf(List.copyOf(own))));
            union.addAll(own);
        }
        List<String> all = List.copyOf(union);
        return new ExpectedScopes(ExpectedScopes.DERIVATION, sources, all, ExpectedScopes.digestOf(all));
    }

    private static void dropScratch(String prefix) {
        ORDER.forEach(database -> Databases.dropScratch(prefix + "_" + database));
    }

    /** The job: dumps in order, reads every fact from a copy, writes the manifest. The dumps stay on the server. */
    static Taken take(String createdBy) {
        List<String> report = new ArrayList<>();
        List<BackupManifest.Database> databases = new ArrayList<>();
        try {
            for (String database : ORDER) {
                String before = Databases.walPosition();
                Databases.dump(database);
                String after = Databases.walPosition();
                Facts facts = read(database, "bak_" + database);
                report.add(facts.line(database));
                databases.add(new BackupManifest.Database(
                        database,
                        database + ".dump",
                        facts.file(),
                        facts.flyway(),
                        facts.epoch(),
                        facts.phase(),
                        facts.watermark(),
                        before,
                        after,
                        facts.tables()));
            }
            BackupManifest.Consistency consistency = consistency("bak", report);
            ExpectedScopes expected = scopes("bak");
            report.addAll(expected.reportLines());
            String reportText = String.join("\n", report) + "\n";
            return new Taken(
                    new BackupManifest(
                            "sandbox",
                            RealControlPlane.DEPLOYMENT,
                            createdBy,
                            ORDER,
                            databases,
                            consistency,
                            sha256(reportText),
                            expected),
                    reportText);
        } finally {
            dropScratch("bak");
        }
    }

    /**
     * The verifier: it reads nothing the job wrote except the manifest and the dumps. It restores every dump into
     * scratch databases of its own, compares each restored fact with the manifest, recomputes the report and returns
     * its digest. It refuses, before anything is attested, if anything differs.
     */
    static String verify(BackupManifest manifest) {
        List<String> report = new ArrayList<>();
        try {
            for (BackupManifest.Database stated : manifest.databases()) {
                String database = stated.name();
                if (!sha256(Databases.dumpBytes(database)).equals(stated.sha256())) {
                    throw new IllegalStateException(database + ".dump does not match the digest in the manifest");
                }
                Facts facts = read(database, "vfy_" + database);
                require(database, "flyway", stated.flyway(), facts.flyway());
                require(database, "gateEpoch", Long.toString(stated.gateEpoch()), Long.toString(facts.epoch()));
                require(database, "gatePhase", stated.gatePhase(), facts.phase());
                require(database, "watermark", Long.toString(stated.watermark()), Long.toString(facts.watermark()));
                require(database, "tableFingerprint", stated.tableFingerprint(), facts.tables());
                report.add(facts.line(database));
            }
            consistency("vfy", report);
            // A manifest of the second format states no scopes: nothing is compared, and nothing is read as empty.
            if (manifest.expected().isPresent()) {
                ExpectedScopes recomputed = scopes("vfy");
                report.addAll(recomputed.reportLines());
                if (!recomputed.equals(manifest.expected().get())) {
                    throw new IllegalStateException("the scopes of the restored copies ("
                            + recomputed.scopes().size() + ") are not the expectedScopes that the manifest states");
                }
            }
            String own = sha256(String.join("\n", report) + "\n");
            if (!own.equals(manifest.verificationReportDigest())) {
                throw new IllegalStateException("the verification report that this restore produces (" + own
                        + ") is not the one in the manifest (" + manifest.verificationReportDigest() + ")");
            }
            return own;
        } finally {
            dropScratch("vfy");
        }
    }

    private static void require(String database, String field, String stated, String restored) {
        if (!stated.equals(restored)) {
            throw new IllegalStateException("the restored copy of " + database + " shows " + field + "=" + restored
                    + " and the manifest states " + stated);
        }
    }

    /** Removes the dumps of the set from the server. */
    static void discard() {
        ORDER.forEach(Databases::discardDump);
    }
}
