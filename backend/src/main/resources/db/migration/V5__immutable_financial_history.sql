CREATE FUNCTION preserve_workspace_history() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    RAISE EXCEPTION 'Workspace history is append-only; use an application reversal' USING ERRCODE = '23514';
END
$$;

CREATE TRIGGER workspace_import_history_immutable BEFORE UPDATE OR DELETE ON workspace_import
FOR EACH ROW EXECUTE FUNCTION preserve_workspace_history();
CREATE TRIGGER workspace_record_history_immutable BEFORE UPDATE OR DELETE ON workspace_record
FOR EACH ROW EXECUTE FUNCTION preserve_workspace_history();
CREATE TRIGGER workspace_settlement_history_immutable BEFORE UPDATE OR DELETE ON workspace_settlement
FOR EACH ROW EXECUTE FUNCTION preserve_workspace_history();
CREATE TRIGGER workspace_allocation_history_immutable BEFORE UPDATE OR DELETE ON workspace_allocation
FOR EACH ROW EXECUTE FUNCTION preserve_workspace_history();
CREATE TRIGGER workspace_match_run_immutable BEFORE UPDATE OR DELETE ON workspace_match_run
FOR EACH ROW EXECUTE FUNCTION preserve_workspace_history();
CREATE TRIGGER workspace_proposal_immutable BEFORE UPDATE OR DELETE ON workspace_proposal
FOR EACH ROW EXECUTE FUNCTION preserve_workspace_history();
CREATE TRIGGER workspace_review_immutable BEFORE UPDATE OR DELETE ON workspace_review
FOR EACH ROW EXECUTE FUNCTION preserve_workspace_history();
CREATE TRIGGER workspace_match_settlement_immutable BEFORE UPDATE OR DELETE ON workspace_match_settlement
FOR EACH ROW EXECUTE FUNCTION preserve_workspace_history();

CREATE TRIGGER workspace_exception_evidence_immutable BEFORE UPDATE OF id, workspace_id, run_id, category, message, related, created_at ON workspace_exception
FOR EACH ROW EXECUTE FUNCTION preserve_workspace_history();
CREATE TRIGGER workspace_exception_delete_immutable BEFORE DELETE ON workspace_exception
FOR EACH ROW EXECUTE FUNCTION preserve_workspace_history();
