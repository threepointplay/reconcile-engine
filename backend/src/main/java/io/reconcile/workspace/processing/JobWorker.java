package io.reconcile.workspace.processing;

import io.reconcile.workspace.processing.JobQueue.Claim;
import io.reconcile.workspace.processing.ProcessingContract.Failure;
import jakarta.annotation.PreDestroy;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/** Bounded worker dispatcher. PostgreSQL remains the only durable queue. */
@Component
@ConditionalOnProperty(prefix = "reconcile", name = "worker-enabled", havingValue = "true")
class JobWorker {

    private static final Logger LOG = LoggerFactory.getLogger(JobWorker.class);

    private final JobQueue jobs;
    private final ProcessorClient client;
    private final ResultValidator validator;
    private final ResultPublisher publisher;
    private final ExecutorService workers;
    private final Semaphore capacity;

    JobWorker(
            JobQueue jobs,
            ProcessorClient client,
            ResultValidator validator,
            ResultPublisher publisher,
            @Value("${reconcile.worker-count}") int workerCount) {
        if (workerCount < 1 || workerCount > 8) {
            throw new IllegalArgumentException("Set RECONCILE_WORKERS between 1 and 8.");
        }
        this.jobs = jobs;
        this.client = client;
        this.validator = validator;
        this.publisher = publisher;
        // A worker stuck in network I/O can outlive the graceful wait. Its lease remains
        // recoverable.
        this.workers =
                Executors.newFixedThreadPool(
                        workerCount,
                        Thread.ofPlatform().daemon().name("reconcile-job-", 1).factory());
        this.capacity = new Semaphore(workerCount);
    }

    @Scheduled(fixedDelayString = "${reconcile.poll-millis}")
    void dispatch() {
        jobs.recoverExpired();
        while (!workers.isShutdown() && capacity.tryAcquire()) {
            boolean dispatched = false;
            try {
                var claim = jobs.claim();
                if (claim.isEmpty()) {
                    return;
                }
                workers.execute(() -> execute(claim.get()));
                dispatched = true;
            } finally {
                if (!dispatched) {
                    capacity.release();
                }
            }
        }
    }

    private void execute(Claim claim) {
        try {
            var request = jobs.request(claim);
            var result = validator.validate(request, client.process(request));
            boolean published = publisher.publish(claim, result);
            LOG.atInfo()
                    .addKeyValue("jobId", claim.jobId())
                    .addKeyValue("runId", claim.runId())
                    .addKeyValue("attempt", claim.attempt())
                    .addKeyValue("published", published)
                    .log("reconciliation_attempt_finished");
        } catch (ProcessingException error) {
            recordFailure(claim, error.failure());
        } catch (RuntimeException error) {
            LOG.atError()
                    .addKeyValue("jobId", claim.jobId())
                    .addKeyValue("runId", claim.runId())
                    .addKeyValue("failureType", error.getClass().getSimpleName())
                    .log("reconciliation_worker_error");
            recordFailure(
                    claim,
                    new Failure(
                            "WORKER_FAILURE", "The workspace could not publish the result.", true));
        } finally {
            capacity.release();
        }
    }

    private void recordFailure(Claim claim, Failure failure) {
        LOG.atWarn()
                .addKeyValue("jobId", claim.jobId())
                .addKeyValue("runId", claim.runId())
                .addKeyValue("attempt", claim.attempt())
                .addKeyValue("code", failure.code())
                .log("reconciliation_attempt_failed");
        try {
            jobs.fail(claim, failure);
        } catch (RuntimeException error) {
            LOG.atError()
                    .addKeyValue("jobId", claim.jobId())
                    .addKeyValue("failureType", error.getClass().getSimpleName())
                    .log("reconciliation_lease_left_for_recovery");
        }
    }

    @PreDestroy
    void stop() {
        workers.shutdown();
        try {
            if (!workers.awaitTermination(10, TimeUnit.SECONDS)) {
                workers.shutdownNow();
            }
        } catch (InterruptedException error) {
            workers.shutdownNow();
            Thread.currentThread().interrupt();
        }
    }
}
