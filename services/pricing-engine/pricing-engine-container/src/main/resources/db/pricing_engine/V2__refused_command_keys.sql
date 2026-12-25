-- A command key has one outcome: the generation it wrote or the refusal that ended it. Without this a refused attempt
-- could be followed by a slower attempt of the same key that writes prices.
ALTER TABLE price_command ALTER COLUMN generation_id DROP NOT NULL;
ALTER TABLE price_command ADD COLUMN refusal_kind text;
ALTER TABLE price_command ADD COLUMN refusal_code text;
ALTER TABLE price_command ADD CONSTRAINT price_command_outcome CHECK (
    (generation_id IS NOT NULL AND refusal_kind IS NULL AND refusal_code IS NULL)
    OR (generation_id IS NULL AND refusal_kind IS NOT NULL AND refusal_code IS NOT NULL));
