-- Optional provenance only. Manual groups never create a proposal decision.
ALTER TABLE workspace_settlement
    ADD COLUMN source_exception_id uuid,
    ADD CHECK (source_exception_id IS NULL OR type = 'MANUAL'),
    ADD FOREIGN KEY (workspace_id, source_exception_id)
        REFERENCES workspace_exception (workspace_id, id);
