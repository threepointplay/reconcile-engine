CREATE TABLE review_decision (
    id uuid PRIMARY KEY,
    run_id uuid NOT NULL,
    exception_id uuid NOT NULL,
    request_key uuid NOT NULL,
    request_sha256 text NOT NULL CHECK (request_sha256 ~ '^[a-f0-9]{64}$'),
    actor varchar(120) NOT NULL CHECK (length(trim(actor)) > 0),
    occurred_at timestamptz NOT NULL DEFAULT now(),
    action text NOT NULL CHECK (action IN (
        'CONFIRM_ASSOCIATION', 'REJECT_CANDIDATE', 'DEFER', 'REQUEST_EVIDENCE',
        'REOPEN', 'NOTE', 'APPLY_EXACT_MATCH'
    )),
    reason varchar(2000) NOT NULL CHECK (length(trim(reason)) > 0),
    invoice_source_row bigint,
    previous_state text NOT NULL CHECK (previous_state IN ('OPEN', 'REVIEWED', 'DEFERRED', 'NEEDS_EVIDENCE')),
    resulting_state text NOT NULL CHECK (resulting_state IN ('OPEN', 'REVIEWED', 'DEFERRED', 'NEEDS_EVIDENCE')),
    resulting_version integer NOT NULL CHECK (resulting_version > 0),
    UNIQUE (run_id, exception_id, request_key),
    UNIQUE (run_id, exception_id, resulting_version),
    UNIQUE (run_id, exception_id, id, invoice_source_row, action),
    CHECK ((invoice_source_row IS NOT NULL) = (
        action IN ('CONFIRM_ASSOCIATION', 'REJECT_CANDIDATE', 'APPLY_EXACT_MATCH')
    )),
    FOREIGN KEY (run_id, exception_id) REFERENCES exception_record (run_id, id),
    FOREIGN KEY (run_id, exception_id, invoice_source_row) REFERENCES candidate_evidence
);

CREATE TABLE financial_resolution (
    id uuid PRIMARY KEY,
    run_id uuid NOT NULL,
    exception_id uuid NOT NULL,
    decision_id uuid NOT NULL UNIQUE,
    decision_action text GENERATED ALWAYS AS ('APPLY_EXACT_MATCH') STORED,
    invoice_source_row bigint NOT NULL,
    currency text NOT NULL,
    amount_minor bigint NOT NULL,
    UNIQUE (run_id, exception_id),
    UNIQUE (run_id, invoice_source_row),
    UNIQUE (run_id, id),
    -- The allocation copies the full immutable candidate amount and currency.
    FOREIGN KEY (run_id, exception_id, invoice_source_row, currency, amount_minor)
        REFERENCES candidate_evidence (run_id, exception_id, invoice_source_row, currency, amount_minor),
    FOREIGN KEY (run_id, exception_id, decision_id, invoice_source_row, decision_action)
        REFERENCES review_decision (run_id, exception_id, id, invoice_source_row, action)
);

CREATE TABLE audit_event (
    id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    run_id uuid NOT NULL REFERENCES reconciliation_run,
    exception_id uuid,
    resolution_id uuid,
    occurred_at timestamptz NOT NULL DEFAULT clock_timestamp(),
    actor varchar(120) NOT NULL,
    event_type text NOT NULL,
    details jsonb NOT NULL CHECK (jsonb_typeof(details) = 'object'),
    FOREIGN KEY (run_id, exception_id) REFERENCES exception_record (run_id, id),
    FOREIGN KEY (run_id, resolution_id) REFERENCES financial_resolution (run_id, id)
);
CREATE INDEX audit_run_history ON audit_event (run_id, occurred_at DESC, id DESC);
CREATE INDEX audit_exception_history ON audit_event (run_id, exception_id, id DESC)
    WHERE exception_id IS NOT NULL;
