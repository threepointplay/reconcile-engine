CREATE TABLE reconciliation_workspace (
    id uuid PRIMARY KEY,
    name varchar(120) NOT NULL CHECK (length(trim(name)) > 0),
    revision bigint NOT NULL DEFAULT 0 CHECK (revision >= 0),
    created_at timestamptz NOT NULL DEFAULT clock_timestamp()
);

CREATE TABLE workspace_import (
    workspace_id uuid NOT NULL REFERENCES reconciliation_workspace,
    id uuid NOT NULL,
    request_sha256 text NOT NULL CHECK (request_sha256 ~ '^[a-f0-9]{64}$'),
    source_namespace varchar(80) NOT NULL,
    kind text NOT NULL CHECK (kind IN ('invoice', 'payment')),
    filename varchar(180) NOT NULL,
    content_sha256 text NOT NULL CHECK (content_sha256 ~ '^[a-f0-9]{64}$'),
    content bytea NOT NULL CHECK (octet_length(content) BETWEEN 1 AND 2097152),
    mapping jsonb NOT NULL CHECK (jsonb_typeof(mapping) = 'object'),
    result jsonb NOT NULL CHECK (jsonb_typeof(result) = 'object'),
    created_at timestamptz NOT NULL DEFAULT clock_timestamp(),
    PRIMARY KEY (workspace_id, id),
    UNIQUE (workspace_id, id, kind, source_namespace)
);
CREATE INDEX workspace_import_history ON workspace_import (workspace_id, created_at DESC, id);

CREATE TABLE workspace_record (
    workspace_id uuid NOT NULL,
    id uuid NOT NULL,
    import_id uuid NOT NULL,
    source_namespace varchar(80) NOT NULL,
    source_id text NOT NULL CHECK (length(source_id) BETWEEN 1 AND 256),
    identifier text NOT NULL CHECK (length(identifier) BETWEEN 1 AND 768),
    kind text NOT NULL CHECK (kind IN ('invoice', 'payment')),
    source_record integer NOT NULL CHECK (source_record >= 2),
    customer_key text CHECK (length(customer_key) BETWEEN 1 AND 768),
    invoice_reference text CHECK (length(invoice_reference) BETWEEN 1 AND 768),
    event_date date NOT NULL,
    currency text NOT NULL CHECK (currency IN ('CAD', 'USD')),
    total_minor bigint NOT NULL CHECK (total_minor > 0),
    CHECK (kind = 'payment' OR (customer_key IS NOT NULL AND invoice_reference IS NULL)),
    PRIMARY KEY (workspace_id, id),
    UNIQUE (workspace_id, kind, source_namespace, identifier),
    UNIQUE (workspace_id, id, kind, currency),
    FOREIGN KEY (workspace_id, import_id, kind, source_namespace)
        REFERENCES workspace_import (workspace_id, id, kind, source_namespace)
);

CREATE TABLE workspace_settlement (
    workspace_id uuid NOT NULL REFERENCES reconciliation_workspace,
    id uuid NOT NULL,
    request_sha256 text NOT NULL CHECK (request_sha256 ~ '^[a-f0-9]{64}$'),
    type text NOT NULL CHECK (type IN ('MANUAL', 'AUTOMATIC', 'CONFIRM', 'REVERSE')),
    actor varchar(120) NOT NULL CHECK (length(trim(actor)) > 0),
    reason varchar(2000) NOT NULL CHECK (length(trim(reason)) > 0),
    reverses_id uuid,
    original_type text CHECK (original_type IN ('MANUAL', 'AUTOMATIC', 'CONFIRM')),
    created_at timestamptz NOT NULL DEFAULT clock_timestamp(),
    CHECK ((type = 'REVERSE') = (reverses_id IS NOT NULL)),
    CHECK ((reverses_id IS NULL) = (original_type IS NULL)),
    PRIMARY KEY (workspace_id, id),
    UNIQUE (workspace_id, id, type),
    UNIQUE (workspace_id, reverses_id),
    FOREIGN KEY (workspace_id, reverses_id, original_type)
        REFERENCES workspace_settlement (workspace_id, id, type)
);

CREATE TABLE workspace_allocation (
    workspace_id uuid NOT NULL,
    settlement_id uuid NOT NULL,
    settlement_type text NOT NULL CHECK (settlement_type IN ('MANUAL', 'AUTOMATIC', 'CONFIRM')),
    payment_id uuid NOT NULL,
    payment_kind text GENERATED ALWAYS AS ('payment') STORED,
    invoice_id uuid NOT NULL,
    invoice_kind text GENERATED ALWAYS AS ('invoice') STORED,
    currency text NOT NULL,
    amount_minor bigint NOT NULL CHECK (amount_minor > 0),
    PRIMARY KEY (workspace_id, settlement_id, payment_id, invoice_id),
    FOREIGN KEY (workspace_id, settlement_id, settlement_type)
        REFERENCES workspace_settlement (workspace_id, id, type),
    FOREIGN KEY (workspace_id, payment_id, payment_kind, currency)
        REFERENCES workspace_record (workspace_id, id, kind, currency),
    FOREIGN KEY (workspace_id, invoice_id, invoice_kind, currency)
        REFERENCES workspace_record (workspace_id, id, kind, currency)
);
CREATE INDEX workspace_allocation_payment ON workspace_allocation (workspace_id, payment_id);
CREATE INDEX workspace_allocation_invoice ON workspace_allocation (workspace_id, invoice_id);
CREATE INDEX workspace_settlement_history ON workspace_settlement (workspace_id, created_at DESC, id);

CREATE VIEW workspace_active_allocation AS
SELECT a.* FROM workspace_allocation a
WHERE NOT EXISTS (
    SELECT 1 FROM workspace_settlement s
    WHERE s.workspace_id = a.workspace_id AND s.reverses_id = a.settlement_id
);

CREATE VIEW workspace_balance AS
SELECT r.*, r.total_minor - COALESCE(allocated.amount, 0) AS remaining_minor
FROM workspace_record r
LEFT JOIN LATERAL (
    SELECT SUM(e.amount_minor) AS amount FROM (
        SELECT a.amount_minor FROM workspace_active_allocation a
        WHERE r.kind = 'invoice' AND a.workspace_id = r.workspace_id AND a.invoice_id = r.id
        UNION ALL
        SELECT a.amount_minor FROM workspace_active_allocation a
        WHERE r.kind = 'payment' AND a.workspace_id = r.workspace_id AND a.payment_id = r.id
    ) e
) allocated ON true;

-- Independent endpoint totals and active-edge totals use numeric SUM to avoid bigint overflow.
CREATE VIEW workspace_control AS
WITH balances AS (
    SELECT workspace_id, currency,
           COALESCE(SUM(total_minor) FILTER (WHERE kind = 'invoice'), 0) AS invoice_total,
           COALESCE(SUM(remaining_minor) FILTER (WHERE kind = 'invoice'), 0) AS outstanding,
           COALESCE(SUM(total_minor) FILTER (WHERE kind = 'payment'), 0) AS payment_total,
           COALESCE(SUM(remaining_minor) FILTER (WHERE kind = 'payment'), 0) AS unapplied,
           bool_and(remaining_minor BETWEEN 0 AND total_minor) AS valid_balances
    FROM workspace_balance GROUP BY workspace_id, currency
), edges AS (
    SELECT workspace_id, currency, SUM(amount_minor) AS allocated
    FROM workspace_active_allocation GROUP BY workspace_id, currency
)
SELECT b.*, COALESCE(e.allocated, 0) AS allocated,
       valid_balances AND invoice_total = outstanding + COALESCE(e.allocated, 0)
                      AND payment_total = unapplied + COALESCE(e.allocated, 0) AS valid
FROM balances b LEFT JOIN edges e USING (workspace_id, currency);

-- The application holds this same workspace lock before reading any balance for a write.
CREATE FUNCTION check_workspace_allocation() RETURNS trigger LANGUAGE plpgsql AS $$
DECLARE
    payment workspace_balance%ROWTYPE;
    invoice workspace_balance%ROWTYPE;
BEGIN
    PERFORM 1 FROM reconciliation_workspace WHERE id = NEW.workspace_id FOR UPDATE;
    SELECT * INTO payment FROM workspace_balance WHERE workspace_id = NEW.workspace_id AND id = NEW.payment_id;
    SELECT * INTO invoice FROM workspace_balance WHERE workspace_id = NEW.workspace_id AND id = NEW.invoice_id;
    IF NEW.amount_minor > payment.remaining_minor OR NEW.amount_minor > invoice.remaining_minor THEN
        RAISE EXCEPTION 'Allocation exceeds an available balance' USING ERRCODE = '23514';
    END IF;
    IF payment.customer_key <> invoice.customer_key OR EXISTS (
        SELECT 1 FROM workspace_active_allocation a
        JOIN workspace_record r ON r.workspace_id = a.workspace_id AND r.id = a.invoice_id
        WHERE a.workspace_id = NEW.workspace_id AND a.payment_id = NEW.payment_id
          AND r.customer_key <> invoice.customer_key
    ) THEN
        RAISE EXCEPTION 'Allocation has contradictory customer identities' USING ERRCODE = '23514';
    END IF;
    RETURN NEW;
END
$$;

CREATE TRIGGER workspace_allocation_limits BEFORE INSERT ON workspace_allocation
FOR EACH ROW EXECUTE FUNCTION check_workspace_allocation();
