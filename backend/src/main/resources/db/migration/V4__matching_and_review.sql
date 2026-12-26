CREATE TABLE workspace_match_run (
    workspace_id uuid NOT NULL REFERENCES reconciliation_workspace,
    id uuid NOT NULL,
    request_sha256 text NOT NULL CHECK (request_sha256 ~ '^[a-f0-9]{64}$'),
    window_days integer NOT NULL CHECK (window_days BETWEEN 0 AND 365),
    auto_references boolean NOT NULL,
    starting_revision bigint NOT NULL,
    ending_revision bigint NOT NULL CHECK (ending_revision >= starting_revision),
    snapshot jsonb NOT NULL CHECK (jsonb_typeof(snapshot) = 'object'),
    created_at timestamptz NOT NULL DEFAULT clock_timestamp(),
    PRIMARY KEY (workspace_id, id)
);
CREATE INDEX workspace_match_history ON workspace_match_run (workspace_id, created_at DESC, id);

CREATE TABLE workspace_exception (
    workspace_id uuid NOT NULL,
    run_id uuid NOT NULL,
    id uuid NOT NULL,
    category text NOT NULL,
    message text NOT NULL,
    related jsonb NOT NULL CHECK (jsonb_typeof(related) = 'array'),
    review_state text NOT NULL DEFAULT 'OPEN' CHECK (review_state IN ('OPEN', 'CONFIRMED', 'REJECTED', 'DISMISSED')),
    created_at timestamptz NOT NULL DEFAULT clock_timestamp(),
    PRIMARY KEY (workspace_id, id),
    FOREIGN KEY (workspace_id, run_id) REFERENCES workspace_match_run,
    UNIQUE (workspace_id, id, run_id)
);
CREATE INDEX workspace_exception_queue ON workspace_exception (workspace_id, run_id, review_state, created_at, id);

CREATE TABLE workspace_proposal (
    workspace_id uuid NOT NULL,
    exception_id uuid NOT NULL,
    id uuid NOT NULL,
    evidence text NOT NULL,
    position integer NOT NULL CHECK (position > 0),
    lines jsonb NOT NULL CHECK (jsonb_typeof(lines) = 'array' AND jsonb_array_length(lines) > 0),
    PRIMARY KEY (workspace_id, exception_id, id),
    UNIQUE (workspace_id, exception_id, position),
    FOREIGN KEY (workspace_id, exception_id) REFERENCES workspace_exception
);

CREATE TABLE workspace_review (
    workspace_id uuid NOT NULL,
    exception_id uuid NOT NULL,
    id uuid NOT NULL,
    proposal_id uuid,
    settlement_id uuid,
    settlement_type text GENERATED ALWAYS AS ('CONFIRM') STORED,
    request_sha256 text NOT NULL CHECK (request_sha256 ~ '^[a-f0-9]{64}$'),
    action text NOT NULL CHECK (action IN ('CONFIRM', 'REJECT', 'DISMISS')),
    actor varchar(120) NOT NULL CHECK (length(trim(actor)) > 0),
    reason varchar(2000) NOT NULL CHECK (length(trim(reason)) > 0),
    resulting_state text NOT NULL CHECK (resulting_state IN ('OPEN', 'CONFIRMED', 'REJECTED', 'DISMISSED')),
    created_at timestamptz NOT NULL DEFAULT clock_timestamp(),
    CHECK ((action = 'CONFIRM') = (settlement_id IS NOT NULL)),
    CHECK ((action = 'DISMISS') = (proposal_id IS NULL)),
    PRIMARY KEY (workspace_id, id),
    UNIQUE (workspace_id, exception_id, proposal_id),
    FOREIGN KEY (workspace_id, exception_id) REFERENCES workspace_exception,
    FOREIGN KEY (workspace_id, exception_id, proposal_id) REFERENCES workspace_proposal,
    FOREIGN KEY (workspace_id, settlement_id, settlement_type) REFERENCES workspace_settlement (workspace_id, id, type)
);

CREATE TABLE workspace_match_settlement (
    workspace_id uuid NOT NULL,
    run_id uuid NOT NULL,
    settlement_id uuid NOT NULL,
    settlement_type text GENERATED ALWAYS AS ('AUTOMATIC') STORED,
    PRIMARY KEY (workspace_id, run_id, settlement_id),
    FOREIGN KEY (workspace_id, run_id) REFERENCES workspace_match_run,
    FOREIGN KEY (workspace_id, settlement_id, settlement_type) REFERENCES workspace_settlement (workspace_id, id, type)
);
