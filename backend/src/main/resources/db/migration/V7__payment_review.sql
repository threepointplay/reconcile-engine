-- Payment decisions can precede a saved run and apply to one member of a group.
CREATE TABLE workspace_payment_review (
    sequence bigint GENERATED ALWAYS AS IDENTITY,
    workspace_id uuid NOT NULL,
    id uuid NOT NULL,
    payment_id uuid NOT NULL,
    kind text GENERATED ALWAYS AS ('payment') STORED,
    currency text NOT NULL,
    remaining_minor bigint NOT NULL CHECK (remaining_minor > 0),
    action text NOT NULL CHECK (action IN ('LEAVE', 'REOPEN')),
    actor varchar(120) NOT NULL CHECK (length(trim(actor)) > 0),
    reason varchar(2000) NOT NULL CHECK (length(trim(reason)) > 0),
    evidence text NOT NULL CHECK (evidence ~ '^[a-f0-9]{64}$'),
    request_sha256 text NOT NULL CHECK (request_sha256 ~ '^[a-f0-9]{64}$'),
    created_at timestamptz NOT NULL DEFAULT clock_timestamp(),
    PRIMARY KEY (workspace_id, id),
    FOREIGN KEY (workspace_id, payment_id, kind, currency)
        REFERENCES workspace_record (workspace_id, id, kind, currency)
);
CREATE UNIQUE INDEX payment_review_history ON workspace_payment_review (workspace_id, sequence DESC);
CREATE INDEX payment_review_latest ON workspace_payment_review (workspace_id, payment_id, sequence DESC);
CREATE TRIGGER payment_review_immutable BEFORE UPDATE OR DELETE ON workspace_payment_review
FOR EACH ROW EXECUTE FUNCTION preserve_workspace_history();
