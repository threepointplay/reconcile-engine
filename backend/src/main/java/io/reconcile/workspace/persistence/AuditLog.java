package io.reconcile.workspace.persistence;

import java.util.Map;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/** Writes audit events under the same transaction as their corresponding state change. */
@Component
public class AuditLog {

    private final JdbcClient jdbc;
    private final DatabaseJson json;

    public AuditLog(JdbcClient jdbc, DatabaseJson json) {
        this.jdbc = jdbc;
        this.json = json;
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public void append(
            UUID runId,
            UUID exceptionId,
            UUID resolutionId,
            String actor,
            String eventType,
            Map<String, ?> details) {
        jdbc.sql(
                        """
                INSERT INTO audit_event (run_id, exception_id, resolution_id, actor, event_type, details)
                VALUES (:runId, :exceptionId, :resolutionId, :actor, :eventType, CAST(:details AS jsonb))
                """)
                .param("runId", runId)
                .param("exceptionId", exceptionId)
                .param("resolutionId", resolutionId)
                .param("actor", actor)
                .param("eventType", eventType)
                .param("details", json.write(details))
                .update();
    }
}
