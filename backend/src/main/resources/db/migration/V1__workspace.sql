CREATE TABLE reconciliation_run (
    id uuid PRIMARY KEY,
    submission_key uuid NOT NULL UNIQUE,
    request_sha256 text NOT NULL CHECK (request_sha256 ~ '^[a-f0-9]{64}$'),
    created_at timestamptz NOT NULL DEFAULT now(),
    review_window_days integer NOT NULL CHECK (review_window_days BETWEEN 0 AND 3652058),
    ai_enabled boolean NOT NULL
);
CREATE INDEX reconciliation_run_history ON reconciliation_run (created_at DESC, id DESC);

CREATE TABLE run_input (
    run_id uuid NOT NULL REFERENCES reconciliation_run,
    kind text NOT NULL CHECK (kind IN ('invoice', 'payment')),
    filename varchar(180) NOT NULL,
    sha256 text NOT NULL CHECK (sha256 ~ '^[a-f0-9]{64}$'),
    content bytea NOT NULL CHECK (octet_length(content) BETWEEN 1 AND 2097152),
    PRIMARY KEY (run_id, kind)
);

CREATE TABLE processing_job (
    id uuid PRIMARY KEY,
    run_id uuid NOT NULL UNIQUE REFERENCES reconciliation_run,
    status text NOT NULL CHECK (status IN ('QUEUED', 'RUNNING', 'COMPLETED', 'FAILED')),
    attempt integer NOT NULL DEFAULT 0 CHECK (attempt BETWEEN 0 AND 3),
    available_at timestamptz NOT NULL DEFAULT now(),
    lease_token uuid UNIQUE,
    lease_until timestamptz,
    finished_at timestamptz,
    error_code text,
    error_message text,
    CHECK ((status = 'RUNNING') = (lease_token IS NOT NULL AND lease_until IS NOT NULL)),
    CHECK ((lease_token IS NULL) = (lease_until IS NULL)),
    CHECK ((status IN ('COMPLETED', 'FAILED')) = (finished_at IS NOT NULL)),
    CHECK ((status = 'FAILED') = (error_code IS NOT NULL AND error_message IS NOT NULL))
);
CREATE INDEX processing_job_queue ON processing_job (available_at, id) WHERE status = 'QUEUED';
CREATE INDEX processing_job_leases ON processing_job (lease_until) WHERE status = 'RUNNING';

CREATE TABLE result_snapshot (
    run_id uuid PRIMARY KEY REFERENCES reconciliation_run,
    version integer NOT NULL CHECK (version = 1),
    sha256 text NOT NULL CHECK (sha256 ~ '^[a-f0-9]{64}$'),
    summary jsonb NOT NULL CHECK (jsonb_typeof(summary) = 'object'),
    controls jsonb NOT NULL CHECK (jsonb_typeof(controls) = 'array'),
    matches jsonb NOT NULL CHECK (jsonb_typeof(matches) = 'array'),
    invoices jsonb NOT NULL CHECK (jsonb_typeof(invoices) = 'array')
);

CREATE TABLE run_artifact (
    run_id uuid NOT NULL REFERENCES result_snapshot,
    filename text NOT NULL CHECK (filename IN (
        'summary.csv', 'control_totals.csv', 'matches.csv', 'invoice_status.csv',
        'exceptions.csv', 'review_candidates.csv', 'report.html', 'ai_review.csv'
    )),
    sha256 text NOT NULL CHECK (sha256 ~ '^[a-f0-9]{64}$'),
    content bytea NOT NULL CHECK (octet_length(content) > 0),
    PRIMARY KEY (run_id, filename)
);

CREATE TABLE exception_record (
    id uuid PRIMARY KEY,
    run_id uuid NOT NULL REFERENCES result_snapshot,
    kind text NOT NULL CHECK (kind IN ('invoice', 'payment')),
    source_row bigint NOT NULL CHECK (source_row >= 2),
    record_id text,
    category text NOT NULL,
    payload jsonb NOT NULL CHECK (jsonb_typeof(payload) = 'object'),
    review_state text NOT NULL DEFAULT 'OPEN' CHECK (
        review_state IN ('OPEN', 'REVIEWED', 'DEFERRED', 'NEEDS_EVIDENCE')
    ),
    version integer NOT NULL DEFAULT 0 CHECK (version >= 0),
    UNIQUE (run_id, kind, source_row),
    UNIQUE (run_id, id)
);
CREATE INDEX exception_queue ON exception_record (run_id, category, review_state, kind, source_row);

CREATE TABLE candidate_evidence (
    run_id uuid NOT NULL,
    exception_id uuid NOT NULL,
    invoice_source_row bigint NOT NULL CHECK (invoice_source_row >= 2),
    currency text NOT NULL CHECK (currency IN ('CAD', 'USD')),
    amount_minor bigint NOT NULL CHECK (amount_minor > 0),
    payload jsonb NOT NULL CHECK (jsonb_typeof(payload) = 'object'),
    PRIMARY KEY (run_id, exception_id, invoice_source_row),
    UNIQUE (run_id, exception_id, invoice_source_row, currency, amount_minor),
    FOREIGN KEY (run_id, exception_id) REFERENCES exception_record (run_id, id)
);

CREATE TABLE ai_advisory (
    run_id uuid NOT NULL,
    exception_id uuid NOT NULL,
    rank integer NOT NULL CHECK (rank >= 0),
    invoice_source_row bigint,
    payload jsonb NOT NULL CHECK (jsonb_typeof(payload) = 'object'),
    PRIMARY KEY (run_id, exception_id, rank),
    CHECK ((rank = 0) = (invoice_source_row IS NULL)),
    FOREIGN KEY (run_id, exception_id) REFERENCES exception_record (run_id, id),
    FOREIGN KEY (run_id, exception_id, invoice_source_row) REFERENCES candidate_evidence
);

CREATE VIEW run_overview AS
SELECT r.id, r.created_at, r.review_window_days, r.ai_enabled,
       j.id AS job_id, j.status, j.attempt, j.finished_at, j.error_code, j.error_message
FROM reconciliation_run r
JOIN processing_job j ON j.run_id = r.id;
