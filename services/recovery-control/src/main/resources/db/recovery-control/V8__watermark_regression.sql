-- S-WM: a service whose watermark is behind the signed floor of the same epoch is fenced (ADR-019 M5).
--
-- The regression is kept on the row of the service and the epoch, so it is sticky: a report that is later
-- above the floor again (the restored counter has caught up) does not lift it. Only another epoch, which
-- is another row, starts clean. The row also holds the first and the latest report and how many reports were
-- refused, so that a service that asks every few seconds changes one row and not the control log.
ALTER TABLE service_watermark
    ADD COLUMN regression_first_reported  bigint,
    ADD COLUMN regression_latest_reported bigint,
    ADD COLUMN regression_count           bigint      NOT NULL DEFAULT 0,
    ADD COLUMN regression_first_at        timestamptz,
    ADD COLUMN regression_logged_at       timestamptz,
    ADD CONSTRAINT service_watermark_regression_shape CHECK (
        (regression_count = 0
            AND regression_first_reported IS NULL AND regression_latest_reported IS NULL
            AND regression_first_at IS NULL AND regression_logged_at IS NULL)
        OR (regression_count > 0
            AND regression_first_reported IS NOT NULL AND regression_latest_reported IS NOT NULL
            AND regression_first_at IS NOT NULL));

CREATE OR REPLACE FUNCTION guard_watermark() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    IF NEW.service <> OLD.service OR NEW.floor_epoch <> OLD.floor_epoch OR NEW.max_seen < OLD.max_seen THEN
        RAISE EXCEPTION 'a watermark never decreases and keeps its epoch';
    END IF;
    -- A regression is never cleared, rewritten or counted down within its epoch.
    IF OLD.regression_count > 0 AND (
            NEW.regression_count < OLD.regression_count
            OR NEW.regression_first_at IS DISTINCT FROM OLD.regression_first_at
            OR NEW.regression_first_reported IS DISTINCT FROM OLD.regression_first_reported
            OR (OLD.regression_logged_at IS NOT NULL
                AND (NEW.regression_logged_at IS NULL OR NEW.regression_logged_at < OLD.regression_logged_at))) THEN
        RAISE EXCEPTION 'a watermark regression is never cleared within its epoch';
    END IF;
    RETURN NEW;
END $$;

GRANT UPDATE (regression_first_reported, regression_latest_reported, regression_count, regression_first_at,
    regression_logged_at) ON service_watermark TO control_app;
