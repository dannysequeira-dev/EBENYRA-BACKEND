-- The line of an offer and, for a derived one, the main market of its family.
ALTER TABLE offer ADD COLUMN line text, ADD COLUMN main_market_id uuid;
