-- Runs after every migration, as the owner role: the limits of the database are the configured limits of the control
-- plane. The placeholders are set from the validated configuration (RecoveryControlConfiguration), never from raw text,
-- so that each is a plain integer. The table has CHECK constraints for the hard ceilings: a value that is not allowed
-- stops the start. At an intermediate target of the migrations the table does not exist yet, and nothing is done.
DO $$
BEGIN
    IF to_regclass('public.recovery_limits') IS NOT NULL THEN
        UPDATE public.recovery_limits SET
            max_runs_per_scope        = ${evidenceMaxRunsPerScope},
            max_bytes_per_incident    = ${evidenceMaxBytesPerIncident},
            max_findings_per_incident = ${evidenceMaxFindingsPerIncident},
            max_outstanding_tickets   = ${ticketsMaxOutstandingPerScope},
            max_tickets_per_scope     = ${ticketsMaxPerScope},
            updated_at                = now()
        WHERE singleton
          AND (max_runs_per_scope, max_bytes_per_incident, max_findings_per_incident, max_outstanding_tickets,
               max_tickets_per_scope)
              IS DISTINCT FROM (${evidenceMaxRunsPerScope}, ${evidenceMaxBytesPerIncident},
               ${evidenceMaxFindingsPerIncident}, ${ticketsMaxOutstandingPerScope}, ${ticketsMaxPerScope});
    END IF;
END $$;
