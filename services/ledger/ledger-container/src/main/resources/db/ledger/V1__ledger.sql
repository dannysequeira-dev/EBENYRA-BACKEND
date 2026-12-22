-- S28 Ledger: append-only balanced journals (ADR-017).

CREATE TABLE journal (
    id             uuid        PRIMARY KEY,
    tenant_id      uuid        NOT NULL,
    book_id        uuid        NOT NULL,
    posting_key    text        NOT NULL,
    payload_hash   char(64)    NOT NULL,
    operation_id   uuid        NOT NULL,
    currency       char(3)     NOT NULL,
    reversal_of    uuid        UNIQUE REFERENCES journal (id),
    created_xact   xid8        NOT NULL DEFAULT pg_current_xact_id(),
    created_at     timestamptz NOT NULL DEFAULT now(),
    UNIQUE (tenant_id, book_id, posting_key),
    -- Defence in depth: one money operation journals at most once, whatever key it presents.
    UNIQUE (tenant_id, book_id, operation_id)
);

CREATE TABLE journal_line (
    journal_id   uuid    NOT NULL REFERENCES journal (id),
    line_no      int     NOT NULL CHECK (line_no > 0),
    account      text    NOT NULL CHECK (account IN (
        'SYNTHETIC_FUNDING_CLEARING', 'PLAYER_CASH_LIABILITY', 'GAMING_STAKES', 'GAMING_PAYOUTS')),
    account_ref  text    NOT NULL,
    side         char(1) NOT NULL CHECK (side IN ('D', 'C')),
    amount_minor bigint  NOT NULL CHECK (amount_minor > 0),
    PRIMARY KEY (journal_id, line_no),
    -- The clearing account is unqualified; every other account names a wallet or a product.
    CHECK ((account = 'SYNTHETIC_FUNDING_CLEARING') = (account_ref = ''))
);
CREATE INDEX journal_line_account ON journal_line (account, account_ref);

CREATE TABLE outbox_event (
    event_id          uuid        PRIMARY KEY,
    sequence          bigint      GENERATED ALWAYS AS IDENTITY,
    event_type        text        NOT NULL,
    schema_version    int         NOT NULL,
    aggregate_type    text        NOT NULL,
    aggregate_id      uuid        NOT NULL,
    aggregate_version bigint      NOT NULL,
    tenant_id         uuid        NOT NULL,
    book_id           uuid        NOT NULL,
    correlation_id    text,
    producer          text        NOT NULL,
    payload           jsonb       NOT NULL,
    recorded_at       timestamptz NOT NULL DEFAULT now(),
    published_at      timestamptz
);

CREATE FUNCTION reject_mutation() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    RAISE EXCEPTION '% is append-only', TG_TABLE_NAME;
END $$;

CREATE TRIGGER journal_append_only BEFORE UPDATE OR DELETE ON journal
    FOR EACH ROW EXECUTE FUNCTION reject_mutation();
CREATE TRIGGER journal_line_append_only BEFORE UPDATE OR DELETE ON journal_line
    FOR EACH ROW EXECUTE FUNCTION reject_mutation();

-- The creating transaction id is always the real one, never a value supplied by the writer.
CREATE FUNCTION stamp_journal() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    NEW.created_xact := pg_current_xact_id();
    RETURN NEW;
END $$;

CREATE TRIGGER journal_stamp BEFORE INSERT ON journal
    FOR EACH ROW EXECUTE FUNCTION stamp_journal();

-- Lines belong to the transaction that created the journal; a committed journal is closed.
CREATE FUNCTION guard_line_insert() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    IF NOT EXISTS (SELECT 1 FROM journal
                   WHERE id = NEW.journal_id AND created_xact = pg_current_xact_id()) THEN
        RAISE EXCEPTION 'journal % is closed', NEW.journal_id;
    END IF;
    RETURN NEW;
END $$;

CREATE TRIGGER journal_line_same_transaction BEFORE INSERT ON journal_line
    FOR EACH ROW EXECUTE FUNCTION guard_line_insert();

-- Verified at commit, whatever code path wrote the rows.
CREATE FUNCTION assert_journal_valid() RETURNS trigger LANGUAGE plpgsql AS $$
DECLARE
    target     journal%ROWTYPE;
    line_count bigint;
    imbalance  numeric;
BEGIN
    -- Fired for the journal and for each of its lines.
    IF TG_TABLE_NAME = 'journal' THEN
        SELECT * INTO target FROM journal WHERE id = NEW.id;
    ELSE
        SELECT * INTO target FROM journal WHERE id = NEW.journal_id;
    END IF;
    SELECT count(*), coalesce(sum(CASE side WHEN 'D' THEN amount_minor ELSE -amount_minor END), 0)
        INTO line_count, imbalance
        FROM journal_line WHERE journal_id = target.id;
    IF line_count < 2 OR imbalance <> 0 THEN
        RAISE EXCEPTION 'journal % is not balanced', target.id;
    END IF;
    IF target.reversal_of IS NOT NULL THEN
        IF NOT EXISTS (SELECT 1 FROM journal o
                       WHERE o.id = target.reversal_of AND o.reversal_of IS NULL
                           AND o.tenant_id = target.tenant_id AND o.book_id = target.book_id
                           AND o.currency = target.currency) THEN
            RAISE EXCEPTION 'journal % has an invalid reversal target', target.id;
        END IF;
        -- A reversal is exactly the original with the sides swapped.
        IF EXISTS (
            (SELECT account, account_ref, side, amount_minor, count(*) FROM journal_line
                WHERE journal_id = target.id GROUP BY 1, 2, 3, 4)
            EXCEPT
            (SELECT account, account_ref, CASE side WHEN 'D' THEN 'C' ELSE 'D' END::char(1),
                    amount_minor, count(*)
                FROM journal_line WHERE journal_id = target.reversal_of GROUP BY 1, 2, 3, 4)
        ) OR line_count <> (SELECT count(*) FROM journal_line WHERE journal_id = target.reversal_of)
        THEN
            RAISE EXCEPTION 'journal % does not mirror the reversed journal', target.id;
        END IF;
    END IF;
    RETURN NULL;
END $$;

CREATE CONSTRAINT TRIGGER journal_valid AFTER INSERT ON journal
    DEFERRABLE INITIALLY DEFERRED FOR EACH ROW EXECUTE FUNCTION assert_journal_valid();
-- Also on lines: forcing the check early with SET CONSTRAINTS cannot let a later line escape it.
CREATE CONSTRAINT TRIGGER journal_line_valid AFTER INSERT ON journal_line
    DEFERRABLE INITIALLY DEFERRED FOR EACH ROW EXECUTE FUNCTION assert_journal_valid();

GRANT SELECT, INSERT ON journal, journal_line, outbox_event TO ledger_app;
