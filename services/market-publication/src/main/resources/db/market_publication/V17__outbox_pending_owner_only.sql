-- Only the triggers write the markers of unsent facts (ADR-028): the service's own login can read them and can
-- neither add nor remove one, so that no statement of the service can make a fact look sent.
-- The path is that of the schema these are migrated into, with temporary tables last so that none can stand in.
DO $$
BEGIN
    EXECUTE format('ALTER FUNCTION outbox_mark_pending() SECURITY DEFINER SET search_path = %I, pg_temp',
        current_schema());
    EXECUTE format('ALTER FUNCTION outbox_clear_pending() SECURITY DEFINER SET search_path = %I, pg_temp',
        current_schema());
END $$;
REVOKE INSERT, DELETE ON outbox_pending FROM market_publication_app;
