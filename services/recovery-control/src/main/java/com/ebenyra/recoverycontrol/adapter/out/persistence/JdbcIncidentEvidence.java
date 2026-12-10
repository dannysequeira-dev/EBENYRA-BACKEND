package com.ebenyra.recoverycontrol.adapter.out.persistence;

import com.ebenyra.recoverycontrol.application.port.IncidentEvidence;
import com.ebenyra.recoverycontrol.domain.CheckpointSequence;
import com.ebenyra.recoverycontrol.domain.EvidenceEntry;
import com.ebenyra.recoverycontrol.domain.EvidenceItem;
import com.ebenyra.recoverycontrol.domain.EvidenceLimitExceeded;
import com.ebenyra.recoverycontrol.domain.EvidenceSet;
import com.ebenyra.recoverycontrol.domain.RecoveryEpoch;
import com.ebenyra.recoverycontrol.domain.RunFindings;
import com.ebenyra.recoverycontrol.domain.SubmittedEvidence;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Types;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/**
 * The statement is stored as submitted, together with a summary of what it says. Every decision reads the summary
 * and never the statement: the queries below name their columns, and none of them names {@code body}. Only
 * {@link #statements} reads the statements, parses them again and refuses a row whose digest, key or incident
 * disagrees with its statement.
 */
@Repository
public class JdbcIncidentEvidence implements IncidentEvidence {

    /** Every column of the summary. The statement itself is not among them. */
    private static final String SUMMARY = """
            incident_id, kind, item_key, digest, log_seq, item_type, statement_epoch, statement_version, run_scope,
            run_status, run_sequence, unexamined, discrepant, orphans, finding_count, run_id, run_digest,
            run_checkpoint, consistent, in_flight, uncertain, inconclusive, finding_id, proposal, q_category,
            q_subject, q_expected_operation, q_intent_hash, q_scope, cmd_owner, cmd_operation, cmd_step,
            step_outcome, escalation_id, escalation_reason, review_disposition, pass_no, pass_scope, progressed,
            retrying, escalations_stated, escalations_digest, run_pending_count, run_pending_digest,
            pass_inventory_count, pass_inventory_digest, pass_unfinished_after, pass_examined, op_scope, op_type,
            op_step_before, op_step_after, op_class, op_receipts_digest""";

    private final JdbcClient jdbc;

    public JdbcIncidentEvidence(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public EvidenceSet summary(UUID incident) {
        List<EvidenceEntry> entries = jdbc.sql("SELECT " + SUMMARY + " FROM incident_evidence WHERE incident_id = :i")
                .param("i", incident)
                .query((row, n) -> entry(row))
                .list();
        long breaches = jdbc.sql("SELECT count(*) FROM evidence_limit_breach WHERE incident_id = :i")
                .param("i", incident)
                .query(Long.class)
                .single();
        Map<String, Long> tickets = new HashMap<>();
        jdbc.sql("SELECT scope, max(run_sequence) FROM run_ticket WHERE incident_id = :i GROUP BY scope")
                .param("i", incident)
                .query((row, n) -> {
                    tickets.put(row.getString(1), row.getLong(2));
                    return n;
                })
                .list();
        return new EvidenceSet(entries, findings(incident), breaches, tickets, lifts(incident));
    }

    @Override
    public Optional<KeptQuarantine> keptQuarantine(String findingId) {
        Optional<Object[]> first = jdbc.sql("""
                        SELECT e.incident_id, e.digest, e.body, i.epoch FROM incident_evidence e
                        JOIN recovery_incident i ON i.incident_id = e.incident_id
                        WHERE e.item_type = 'QUARANTINE' AND e.item_key = :finding
                        ORDER BY e.log_seq LIMIT 1""")
                .param("finding", findingId)
                .query((row, n) -> new Object[] {
                    row.getObject("incident_id", UUID.class),
                    row.getString("digest"),
                    row.getBytes("body"),
                    row.getLong("epoch")
                })
                .optional();
        if (first.isEmpty()) {
            return Optional.empty();
        }
        UUID incident = (UUID) first.get()[0];
        SubmittedEvidence kept = SubmittedEvidence.parseStored((byte[]) first.get()[2]);
        if (!kept.digest().equals(first.get()[1])
                || !(kept.item() instanceof EvidenceItem.Quarantine quarantine)
                || !quarantine.findingId().equals(findingId)) {
            throw new IllegalStateException("Stored evidence disagrees with its statement");
        }
        Optional<Applied> applied = jdbc.sql("""
                        SELECT digest, log_seq FROM incident_evidence
                        WHERE incident_id = :incident AND item_type = 'QUARANTINE_APPLIED' AND item_key = :key""")
                .param("incident", incident)
                .param("key", findingId + "/applied")
                .query((row, n) -> new Applied(row.getString("digest"), row.getLong("log_seq")))
                .optional();
        return Optional.of(new KeptQuarantine(incident, (Long) first.get()[3], quarantine, kept.digest(), applied));
    }

    @Override
    public List<EvidenceSet.Lift> lifts(UUID incident) {
        return jdbc.sql("""
                        SELECT finding_id, request_digest, authorization_digest, applied_digest IS NOT NULL AS applied
                        FROM lift_authorization WHERE incident_id = :incident ORDER BY finding_id""")
                .param("incident", incident)
                .query((row, n) -> new EvidenceSet.Lift(
                        row.getString("finding_id"),
                        row.getString("request_digest"),
                        row.getString("authorization_digest"),
                        row.getBoolean("applied")))
                .list();
    }

    @Override
    public EvidenceSet relevantTo(UUID incident, EvidenceItem item) {
        Map<String, EvidenceEntry> needed = new LinkedHashMap<>();
        switch (item) {
            case EvidenceItem.EscalationReview review -> escalation(incident, review.escalationId(), needed);
            case EvidenceItem.EscalationResolution resolution -> {
                escalation(incident, resolution.escalationId(), needed);
                // An unfinished operation is superseded only by a pass that records it ended: that record.
                jdbc.sql("SELECT " + SUMMARY + " FROM incident_evidence"
                                + " WHERE incident_id = :i AND item_type = 'REASSERTION_OPERATION'"
                                + " AND pass_no = :pass AND cmd_operation IN (SELECT cmd_operation FROM incident_evidence"
                                + " WHERE incident_id = :i AND kind = 'ESCALATION' AND item_key = :id)")
                        .param("i", incident)
                        .param("pass", resolution.pass())
                        .param("id", resolution.escalationId())
                        .query((row, n) -> entry(row))
                        .list()
                        .forEach(entry -> add(needed, Optional.of(entry)));
            }
            case EvidenceItem.QuarantineApplied applied ->
                add(needed, one(incident, "QUARANTINE", applied.findingId()));
            case EvidenceItem.Quarantine quarantine -> forQuarantine(incident, quarantine, needed);
            default -> {
                // Nothing that is kept decides whether this item is acceptable.
            }
        }
        return new EvidenceSet(new ArrayList<>(needed.values()), findings(incident), 0);
    }

    private void escalation(UUID incident, String id, Map<String, EvidenceEntry> into) {
        add(into, one(incident, "ESCALATION", id));
    }

    /**
     * The runs that name the finding, the newest run of each of their scopes, and the quarantines of the same
     * subject: what {@code EvidenceSet.requireQuarantinable} compares the quarantine with.
     */
    private void forQuarantine(UUID incident, EvidenceItem.Quarantine quarantine, Map<String, EvidenceEntry> into) {
        Set<String> keys = findings(incident).runsNaming(quarantine.findingId());
        Set<String> scopes = new LinkedHashSet<>();
        if (!keys.isEmpty()) {
            jdbc.sql("SELECT " + SUMMARY + " FROM incident_evidence"
                            + " WHERE incident_id = :i AND kind = 'RUN' AND item_key IN (:keys)")
                    .param("i", incident)
                    .param("keys", keys)
                    .query((row, n) -> entry(row))
                    .list()
                    .forEach(entry -> {
                        add(into, Optional.of(entry));
                        scopes.add(((EvidenceItem.Run) entry.item()).scope());
                    });
        }
        for (String scope : scopes) {
            add(
                    into,
                    jdbc.sql("SELECT " + SUMMARY + " FROM incident_evidence"
                                    + " WHERE incident_id = :i AND kind = 'RUN' AND statement_version = 2"
                                    + " AND run_scope = :scope ORDER BY run_sequence DESC LIMIT 1")
                            .param("i", incident)
                            .param("scope", scope)
                            .query((row, n) -> entry(row))
                            .optional());
        }
        jdbc.sql("SELECT " + SUMMARY + " FROM incident_evidence"
                        + " WHERE incident_id = :i AND item_type = 'QUARANTINE' AND q_subject = :subject")
                .param("i", incident)
                .param("subject", quarantine.subject())
                .query((row, n) -> entry(row))
                .list()
                .forEach(entry -> add(into, Optional.of(entry)));
    }

    private Optional<EvidenceEntry> one(UUID incident, String kind, String key) {
        return jdbc.sql("SELECT " + SUMMARY + " FROM incident_evidence"
                        + " WHERE incident_id = :i AND kind = :kind AND item_key = :key")
                .param("i", incident)
                .param("kind", kind)
                .param("key", key)
                .query((row, n) -> entry(row))
                .optional();
    }

    private static void add(Map<String, EvidenceEntry> into, Optional<EvidenceEntry> entry) {
        entry.ifPresent(
                found -> into.put(found.item().kind() + "/" + found.item().key(), found));
    }

    @Override
    public Optional<String> keptDigest(UUID incident, EvidenceItem item) {
        return jdbc.sql("""
                        SELECT digest FROM incident_evidence
                        WHERE incident_id = :i AND kind = :kind AND item_key = :key""")
                .param("i", incident)
                .param("kind", item.kind().name())
                .param("key", item.key())
                .query(String.class)
                .optional();
    }

    @Override
    public Usage usage(UUID incident, String scope) {
        return jdbc.sql("""
                        SELECT count(*) FILTER (WHERE statement_version = 2 AND run_scope = :scope) AS runs,
                               coalesce(sum(body_bytes), 0) AS bytes,
                               coalesce(sum(finding_count), 0) AS findings
                        FROM incident_evidence WHERE incident_id = :i""")
                .param("i", incident)
                .param("scope", scope, Types.VARCHAR)
                .query((row, n) -> new Usage(row.getLong("runs"), row.getLong("bytes"), row.getLong("findings")))
                .single();
    }

    @Override
    public void keep(SubmittedEvidence evidence, long logSequence) {
        // The summary columns are what the database checks. They say what the statement says; a CHECK binds the
        // columns to each other, not to the body, so the binding shown to an authority is built from the statements.
        EvidenceItem item = evidence.item();
        EvidenceItem.Run run = item instanceof EvidenceItem.Run kept ? kept : null;
        EvidenceItem.Run.Counters counters = run == null ? null : run.counters();
        EvidenceItem.Quarantine quarantine = item instanceof EvidenceItem.Quarantine kept ? kept : null;
        EvidenceItem.QuarantineApplied applied = item instanceof EvidenceItem.QuarantineApplied kept ? kept : null;
        EvidenceItem.ReassertionStep step = item instanceof EvidenceItem.ReassertionStep kept ? kept : null;
        EvidenceItem.ReassertionPass pass = item instanceof EvidenceItem.ReassertionPass kept ? kept : null;
        EvidenceItem.ReassertionPass.Examination examination = pass == null ? null : pass.examination();
        EvidenceItem.ReassertionOperation operationItem =
                item instanceof EvidenceItem.ReassertionOperation kept ? kept : null;
        EvidenceItem.Run.Pending pending = run == null ? null : run.pending();
        EvidenceItem.Escalation escalation = item instanceof EvidenceItem.Escalation kept ? kept : null;
        EvidenceItem.EscalationResolution resolution =
                item instanceof EvidenceItem.EscalationResolution kept ? kept : null;
        EvidenceItem.EscalationReview review = item instanceof EvidenceItem.EscalationReview kept ? kept : null;
        Integer passNumber = pass != null
                ? Integer.valueOf(pass.pass())
                : operationItem != null
                        ? Integer.valueOf(operationItem.pass())
                        : resolution != null ? Integer.valueOf(resolution.pass()) : null;
        try {
            jdbc.sql("""
                            INSERT INTO incident_evidence (incident_id, kind, item_key, digest, body, log_seq,
                                item_type, body_bytes, statement_epoch,
                                statement_version, run_scope, run_status, run_sequence, unexamined, discrepant,
                                orphans, finding_count, run_id, run_digest, run_checkpoint, consistent, in_flight,
                                uncertain, inconclusive, finding_id, proposal, q_category, q_subject,
                                q_expected_operation, q_intent_hash, q_scope, cmd_owner, cmd_operation, cmd_step,
                                step_outcome, escalation_id, escalation_reason, review_disposition, pass_no,
                                pass_scope, progressed, retrying, escalations_stated, escalations_digest,
                                run_pending_count, run_pending_digest, pass_inventory_count, pass_inventory_digest,
                                pass_unfinished_after, pass_examined, op_scope, op_type, op_step_before,
                                op_step_after, op_class, op_receipts_digest)
                            VALUES (:incident, :kind, :key, :digest, :body, :sequence,
                                :type, :bytes, :epoch,
                                :version, :scope, :status, :runSequence, :unexamined, :discrepant,
                                :orphans, :findings, :runId, :runDigest, :runCheckpoint, :consistent, :inFlight,
                                :uncertain, :inconclusive, :findingId, :proposal, :category, :subject,
                                :expectedOperation, :intentHash, :quarantineScope, :owner, :operation, :step,
                                :outcome, :escalationId, :reason, :disposition, :passNo,
                                :passScope, :progressed, :retrying, :escalationsStated, :escalationsDigest,
                                :pendingCount, :pendingDigest, :inventoryCount, :inventoryDigest,
                                :unfinishedAfter, :examined, :opScope, :opType, :opBefore, :opAfter, :opClass,
                                :opReceipts)""")
                    .param("incident", evidence.incident())
                    .param("kind", item.kind().name())
                    .param("key", item.key())
                    .param("digest", evidence.digest())
                    .param("body", evidence.statement().bytes())
                    .param("sequence", logSequence)
                    .param("type", typeOf(item))
                    .param("bytes", evidence.statement().bytes().length)
                    .param("epoch", evidence.epoch().value())
                    .param("version", run == null ? null : 2, Types.INTEGER)
                    .param("scope", run == null ? null : run.scope(), Types.VARCHAR)
                    .param("status", run == null ? null : run.status().name(), Types.VARCHAR)
                    .param("runSequence", run == null ? null : run.runSequence(), Types.BIGINT)
                    .param("unexamined", counters == null ? null : counters.unexamined(), Types.BIGINT)
                    .param("discrepant", counters == null ? null : counters.discrepant(), Types.BIGINT)
                    .param("orphans", counters == null ? null : counters.orphans(), Types.BIGINT)
                    .param("findings", run == null ? null : run.findingCount(), Types.BIGINT)
                    .param("runId", run == null ? null : run.runId(), Types.VARCHAR)
                    .param("runDigest", run == null ? null : run.runDigest(), Types.CHAR)
                    .param(
                            "runCheckpoint",
                            run == null ? null : run.checkpoint().value(),
                            Types.BIGINT)
                    .param("consistent", counters == null ? null : counters.consistent(), Types.BIGINT)
                    .param("inFlight", counters == null ? null : counters.inFlight(), Types.BIGINT)
                    .param("uncertain", counters == null ? null : counters.uncertain(), Types.BIGINT)
                    .param("inconclusive", counters == null ? null : counters.inconclusive(), Types.BIGINT)
                    .param(
                            "findingId",
                            quarantine != null ? quarantine.findingId() : applied != null ? applied.findingId() : null,
                            Types.VARCHAR)
                    .param(
                            "proposal",
                            quarantine != null ? quarantine.proposal() : applied != null ? applied.proposal() : null,
                            Types.CHAR)
                    .param("category", quarantine == null ? null : quarantine.category(), Types.VARCHAR)
                    .param("subject", quarantine == null ? null : quarantine.subject(), Types.VARCHAR)
                    .param(
                            "expectedOperation",
                            quarantine == null ? null : quarantine.expectedOperation(),
                            Types.VARCHAR)
                    .param("intentHash", quarantine == null ? null : quarantine.intentHash(), Types.CHAR)
                    .param("quarantineScope", quarantine == null ? null : quarantine.scope(), Types.VARCHAR)
                    .param(
                            "owner",
                            step != null ? step.owner() : escalation != null ? escalation.owner() : null,
                            Types.VARCHAR)
                    .param(
                            "operation",
                            step != null
                                    ? step.operation()
                                    : escalation != null
                                            ? escalation.operation()
                                            : operationItem != null ? operationItem.operation() : null,
                            Types.VARCHAR)
                    .param(
                            "step",
                            step != null ? step.step() : escalation != null ? escalation.step() : null,
                            Types.VARCHAR)
                    .param("outcome", step == null ? null : step.outcome().name(), Types.VARCHAR)
                    .param(
                            "escalationId",
                            escalation != null
                                    ? escalation.id()
                                    : resolution != null
                                            ? resolution.escalationId()
                                            : review != null ? review.escalationId() : null,
                            Types.VARCHAR)
                    .param("reason", escalation == null ? null : escalation.reason(), Types.VARCHAR)
                    .param("disposition", review == null ? null : review.disposition(), Types.VARCHAR)
                    .param("passNo", passNumber, Types.INTEGER)
                    .param("passScope", pass == null ? null : pass.scope(), Types.VARCHAR)
                    .param("progressed", pass == null ? null : pass.progressed(), Types.BIGINT)
                    .param("retrying", pass == null ? null : pass.retrying(), Types.BIGINT)
                    .param("escalationsStated", pass == null ? null : pass.escalations(), Types.BIGINT)
                    .param("escalationsDigest", pass == null ? null : pass.escalationsDigest(), Types.CHAR)
                    .param("pendingCount", pending == null ? null : pending.count(), Types.BIGINT)
                    .param("pendingDigest", pending == null ? null : pending.digest(), Types.CHAR)
                    .param("inventoryCount", examination == null ? null : examination.inventoryCount(), Types.BIGINT)
                    .param("inventoryDigest", examination == null ? null : examination.inventoryDigest(), Types.CHAR)
                    .param("unfinishedAfter", examination == null ? null : examination.unfinishedAfter(), Types.BIGINT)
                    .param("examined", examination == null ? null : examination.examined(), Types.BIGINT)
                    .param("opScope", operationItem == null ? null : operationItem.scope(), Types.VARCHAR)
                    .param("opType", operationItem == null ? null : operationItem.type(), Types.VARCHAR)
                    .param("opBefore", operationItem == null ? null : operationItem.stepBefore(), Types.VARCHAR)
                    .param("opAfter", operationItem == null ? null : operationItem.stepAfter(), Types.VARCHAR)
                    .param(
                            "opClass",
                            operationItem == null
                                    ? null
                                    : operationItem.operationClass().name(),
                            Types.VARCHAR)
                    .param("opReceipts", operationItem == null ? null : operationItem.receiptsDigest(), Types.CHAR)
                    .update();
            if (run != null) {
                keepFindings(evidence, run);
            }
        } catch (DataAccessException refused) {
            EvidenceLimitExceeded limit =
                    limitOf(refused, run == null ? null : run.scope()).orElse(null);
            if (limit != null) {
                throw limit;
            }
            throw refused;
        }
    }

    /** All findings of a run in two statements, not in one round trip each. */
    private void keepFindings(SubmittedEvidence evidence, EvidenceItem.Run run) {
        if (run.findings().isEmpty()) {
            return;
        }
        String ids = run.findings().stream().map(EvidenceItem.Run.Finding::id).collect(Collectors.joining(","));
        String kinds =
                run.findings().stream().map(EvidenceItem.Run.Finding::kind).collect(Collectors.joining(","));
        String proposals =
                run.findings().stream().map(EvidenceItem.Run.Finding::proposal).collect(Collectors.joining(","));
        // The slot of a finding is its place in the statement, from 1: the database refuses a slot that the run does
        // not state, and a slot that is taken, so that a finding of a committed run can not be added.
        jdbc.sql("""
                        INSERT INTO run_finding (incident_id, run_key, finding_id, finding_kind, proposal, ordinal)
                        SELECT :incident, :key, f.id, f.kind, f.proposal, f.ordinal
                        FROM unnest(string_to_array(:ids, ','), string_to_array(:kinds, ','),
                                    string_to_array(:proposals, ',')) WITH ORDINALITY AS f(id, kind, proposal, ordinal)""")
                .param("incident", evidence.incident())
                .param("key", run.key())
                .param("ids", ids)
                .param("kinds", kinds)
                .param("proposals", proposals)
                .update();
        jdbc.sql("""
                        INSERT INTO incident_finding (incident_id, finding_id, scope)
                        SELECT :incident, f.id, :scope FROM unnest(string_to_array(:ids, ',')) AS f(id)
                        ON CONFLICT (incident_id, finding_id, scope) DO NOTHING""")
                .param("incident", evidence.incident())
                .param("scope", run.scope())
                .param("ids", ids)
                .update();
    }

    /** The limit that the database refused, if that is what failed. */
    private static Optional<EvidenceLimitExceeded> limitOf(Throwable failure, String scope) {
        for (Throwable cause = failure; cause != null; cause = cause.getCause()) {
            if (cause instanceof SQLException sql && sql.getSQLState() != null) {
                switch (sql.getSQLState()) {
                    case "EV001" -> {
                        return Optional.of(new EvidenceLimitExceeded(
                                EvidenceLimitExceeded.Limit.RUNS_PER_SCOPE,
                                "The scope " + scope + " already has the most runs that an incident keeps"));
                    }
                    case "EV002" -> {
                        return Optional.of(new EvidenceLimitExceeded(
                                EvidenceLimitExceeded.Limit.BYTES_PER_INCIDENT,
                                "The incident already holds the most bytes of evidence that it keeps"));
                    }
                    case "EV003" -> {
                        return Optional.of(new EvidenceLimitExceeded(
                                EvidenceLimitExceeded.Limit.FINDINGS_PER_INCIDENT,
                                "The incident already states the most findings that it keeps"));
                    }
                    default -> {
                        return Optional.empty();
                    }
                }
            }
        }
        return Optional.empty();
    }

    @Override
    public Map<String, String> findingScopes(UUID incident, Collection<String> findingIds) {
        Map<String, String> scopes = new HashMap<>();
        if (findingIds.isEmpty()) {
            return scopes;
        }
        jdbc.sql("""
                        SELECT finding_id, scope FROM incident_finding
                        WHERE incident_id = :incident AND finding_id = ANY (string_to_array(:ids, ','))""")
                .param("incident", incident)
                .param("ids", String.join(",", findingIds))
                .query((row, n) -> scopes.put(row.getString("finding_id"), row.getString("scope")))
                .list();
        return scopes;
    }

    @Override
    public List<SubmittedEvidence> statements(UUID incident) {
        return jdbc.sql("""
                        SELECT kind, item_key, digest, body FROM incident_evidence
                        WHERE incident_id = :incident ORDER BY log_seq""")
                .param("incident", incident)
                .query((row, n) -> {
                    SubmittedEvidence evidence = SubmittedEvidence.parseStored(row.getBytes("body"));
                    if (!evidence.digest().equals(row.getString("digest"))
                            || !evidence.incident().equals(incident)
                            || !evidence.item().kind().name().equals(row.getString("kind"))
                            || !evidence.item().key().equals(row.getString("item_key"))) {
                        throw new IllegalStateException("Stored evidence disagrees with its statement");
                    }
                    return evidence;
                })
                .list();
    }

    @Override
    public void recordLimitBreach(UUID incident, long logSequence, String limit, String scope, String digest) {
        jdbc.sql("""
                        INSERT INTO evidence_limit_breach (incident_id, log_seq, limit_name, scope, submission_digest)
                        VALUES (:incident, :log, :limit, :scope, :digest)""")
                .param("incident", incident)
                .param("log", logSequence)
                .param("limit", limit)
                .param("scope", scope, Types.VARCHAR)
                .param("digest", digest)
                .update();
    }

    private RunFindings findings(UUID incident) {
        return new RunFindings() {
            @Override
            public List<EvidenceItem.Run.Finding> of(EvidenceItem.Run run) {
                return jdbc.sql("""
                                SELECT finding_id, finding_kind, proposal FROM run_finding
                                WHERE incident_id = :i AND run_key = :key ORDER BY finding_id""")
                        .param("i", incident)
                        .param("key", run.key())
                        .query((row, n) -> finding(row))
                        .list();
            }

            @Override
            public Optional<EvidenceItem.Run.Finding> find(EvidenceItem.Run run, String findingId) {
                return jdbc.sql("""
                                SELECT finding_id, finding_kind, proposal FROM run_finding
                                WHERE incident_id = :i AND run_key = :key AND finding_id = :id""")
                        .param("i", incident)
                        .param("key", run.key())
                        .param("id", findingId)
                        .query((row, n) -> finding(row))
                        .optional();
            }

            @Override
            public Set<String> runsNaming(String findingId) {
                return Set.copyOf(jdbc.sql("""
                                        SELECT run_key FROM run_finding
                                        WHERE incident_id = :i AND finding_id = :id""")
                        .param("i", incident)
                        .param("id", findingId)
                        .query(String.class)
                        .list());
            }
        };
    }

    private static EvidenceItem.Run.Finding finding(ResultSet row) throws SQLException {
        return new EvidenceItem.Run.Finding(
                row.getString("finding_id"), row.getString("finding_kind"), row.getString("proposal"));
    }

    private static String typeOf(EvidenceItem item) {
        return switch (item) {
            case EvidenceItem.Run run -> "RUN";
            case EvidenceItem.Quarantine quarantine -> "QUARANTINE";
            case EvidenceItem.QuarantineApplied applied -> "QUARANTINE_APPLIED";
            case EvidenceItem.ReassertionStep step -> "REASSERTION_STEP";
            case EvidenceItem.ReassertionPass pass -> "REASSERTION_PASS";
            case EvidenceItem.ReassertionOperation operation -> "REASSERTION_OPERATION";
            case EvidenceItem.Escalation escalation -> "ESCALATION";
            case EvidenceItem.EscalationResolution resolution -> "ESCALATION_RESOLUTION";
            case EvidenceItem.EscalationReview review -> "ESCALATION_REVIEW";
        };
    }

    /** Builds the item from the summary columns alone, and refuses a row whose columns contradict its own key. */
    private static EvidenceEntry entry(ResultSet row) throws SQLException {
        String type = row.getString("item_type");
        EvidenceItem item = switch (type) {
            case "RUN" -> run(row);
            case "QUARANTINE" ->
                new EvidenceItem.Quarantine(
                        row.getString("q_category"),
                        row.getString("q_subject"),
                        row.getString("q_expected_operation"),
                        row.getString("q_intent_hash"),
                        row.getString("finding_id"),
                        row.getString("q_scope"));
            case "QUARANTINE_APPLIED" ->
                new EvidenceItem.QuarantineApplied(row.getString("finding_id"), row.getString("proposal"));
            case "REASSERTION_STEP" ->
                new EvidenceItem.ReassertionStep(
                        row.getString("cmd_owner"),
                        row.getString("cmd_operation"),
                        row.getString("cmd_step"),
                        EvidenceItem.ReassertionStep.Outcome.valueOf(row.getString("step_outcome")));
            case "REASSERTION_PASS" ->
                new EvidenceItem.ReassertionPass(
                        row.getInt("pass_no"),
                        row.getString("pass_scope"),
                        row.getLong("progressed"),
                        row.getLong("retrying"),
                        row.getLong("escalations_stated"),
                        row.getString("escalations_digest"),
                        // A pass/1 states no inventory, and its row has none: it is never read as one.
                        row.getObject("pass_inventory_count") == null
                                ? null
                                : new EvidenceItem.ReassertionPass.Examination(
                                        row.getLong("pass_inventory_count"),
                                        row.getString("pass_inventory_digest"),
                                        row.getLong("pass_unfinished_after"),
                                        row.getLong("pass_examined")));
            case "REASSERTION_OPERATION" ->
                new EvidenceItem.ReassertionOperation(
                        row.getInt("pass_no"),
                        row.getString("cmd_operation"),
                        row.getString("op_scope"),
                        row.getString("op_type"),
                        row.getString("op_step_before"),
                        row.getString("op_step_after"),
                        EvidenceItem.ReassertionOperation.OperationClass.valueOf(row.getString("op_class")),
                        row.getString("op_receipts_digest"));
            case "ESCALATION" ->
                new EvidenceItem.Escalation(
                        row.getString("escalation_id"),
                        row.getString("cmd_owner"),
                        row.getString("cmd_operation"),
                        row.getString("cmd_step"),
                        row.getString("escalation_reason"));
            case "ESCALATION_RESOLUTION" ->
                new EvidenceItem.EscalationResolution(row.getString("escalation_id"), row.getInt("pass_no"));
            case "ESCALATION_REVIEW" ->
                new EvidenceItem.EscalationReview(row.getString("escalation_id"), row.getString("review_disposition"));
            default -> throw new IllegalStateException("Unknown kind of stored evidence " + type);
        };
        if (!item.kind().name().equals(row.getString("kind")) || !item.key().equals(row.getString("item_key"))) {
            throw new IllegalStateException("Stored evidence disagrees with its summary");
        }
        return new EvidenceEntry(
                item,
                row.getString("digest"),
                new RecoveryEpoch(row.getLong("statement_epoch")),
                row.getLong("log_seq"));
    }

    private static EvidenceItem.Run run(ResultSet row) throws SQLException {
        boolean legacy = row.getInt("statement_version") == 1;
        EvidenceItem.Run.Counters counters = legacy
                ? null
                : new EvidenceItem.Run.Counters(
                        row.getLong("consistent"),
                        row.getLong("in_flight"),
                        row.getLong("uncertain"),
                        row.getLong("inconclusive"),
                        row.getLong("discrepant"),
                        row.getLong("orphans"));
        return new EvidenceItem.Run(
                row.getString("run_scope"),
                row.getString("run_id"),
                legacy ? 0 : row.getLong("run_sequence"),
                new CheckpointSequence(row.getLong("run_checkpoint")),
                EvidenceItem.RunStatus.valueOf(row.getString("run_status")),
                row.getString("run_digest"),
                counters,
                row.getLong("finding_count"),
                List.of(),
                // A run/2 states no pending operations, and its row has none: it is never read as having read them.
                row.getObject("run_pending_count") == null
                        ? null
                        : new EvidenceItem.Run.Pending(
                                row.getLong("run_pending_count"), row.getString("run_pending_digest")));
    }
}
