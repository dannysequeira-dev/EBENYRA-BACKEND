-- S35: what an offered market is defined as, for display grouping. Null for an offer told before it was stated.
ALTER TABLE offer
    ADD COLUMN template_id uuid,
    ADD COLUMN template_revision integer,
    ADD COLUMN period_code text,
    ADD CONSTRAINT offer_market_type CHECK (
        (template_id IS NULL) = (template_revision IS NULL) AND (template_id IS NULL) = (period_code IS NULL));
