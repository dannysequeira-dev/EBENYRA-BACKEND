-- S35: the sport of an offered market, which its grouping names with the template. Null for an offer told before.
ALTER TABLE offer
    ADD COLUMN sport_id uuid,
    ADD CONSTRAINT offer_market_sport CHECK (sport_id IS NULL OR template_id IS NOT NULL);
