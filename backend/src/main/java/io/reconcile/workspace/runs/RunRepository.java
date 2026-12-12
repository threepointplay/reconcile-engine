package io.reconcile.workspace.runs;

import io.reconcile.workspace.api.ApiModels.JobStatus;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;

interface RunRepository extends JpaRepository<RunOverview, UUID> {

    Page<RunOverview> findByStatus(JobStatus status, Pageable pageable);

    Optional<RunOverview> findByJobId(UUID jobId);
}
