package io.reconcile.workspace.runs;

import io.reconcile.workspace.api.ApiModels.JobStatus;
import io.reconcile.workspace.api.ApiModels.Run;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;
import java.util.UUID;
import org.hibernate.annotations.Immutable;

/** Read-only JPA projection over a run and its transactional job status. */
@Entity
@Immutable
@Table(name = "run_overview")
class RunOverview {

    @Id private UUID id;
    private UUID jobId;

    @Enumerated(EnumType.STRING)
    private JobStatus status;

    private int attempt;
    private Instant createdAt;
    private Instant finishedAt;
    private int reviewWindowDays;
    private boolean aiEnabled;
    private String errorCode;
    private String errorMessage;

    protected RunOverview() {}

    Run response() {
        return new Run(
                id,
                jobId,
                status,
                attempt,
                createdAt,
                finishedAt,
                reviewWindowDays,
                aiEnabled,
                errorCode,
                errorMessage);
    }
}
