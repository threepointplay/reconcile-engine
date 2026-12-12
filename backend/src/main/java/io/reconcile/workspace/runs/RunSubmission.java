package io.reconcile.workspace.runs;

import io.reconcile.workspace.api.ApiException;
import io.reconcile.workspace.persistence.AuditLog;
import io.reconcile.workspace.persistence.Fingerprints;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.multipart.MultipartFile;

/** Stores both input bytes and the queued job atomically under a client submission key. */
@Service
public class RunSubmission {

    static final int MAX_FILE_BYTES = 2 * 1024 * 1024;

    private final JdbcClient jdbc;
    private final AuditLog audit;

    public RunSubmission(JdbcClient jdbc, AuditLog audit) {
        this.jdbc = jdbc;
        this.audit = audit;
    }

    /**
     * Replays return the original run ID when the files and options agree. The unique insert waits
     * for a competing submission to commit before comparing its fingerprint.
     */
    @Transactional
    public UUID submit(
            UUID key, MultipartFile invoiceFile, MultipartFile paymentFile, int days, boolean ai) {
        Input invoices = read("invoice", invoiceFile);
        Input payments = read("payment", paymentFile);
        String canonical =
                String.join(
                        "\n",
                        invoices.filename(),
                        invoices.sha256(),
                        payments.filename(),
                        payments.sha256(),
                        Integer.toString(days),
                        Boolean.toString(ai));
        String fingerprint = Fingerprints.sha256(canonical);
        UUID proposedId = UUID.randomUUID();

        int inserted =
                jdbc.sql(
                                """
                INSERT INTO reconciliation_run (id, submission_key, request_sha256, review_window_days, ai_enabled)
                VALUES (:id, :key, :hash, :days, :ai)
                ON CONFLICT (submission_key) DO NOTHING
                """)
                        .param("id", proposedId)
                        .param("key", key)
                        .param("hash", fingerprint)
                        .param("days", days)
                        .param("ai", ai)
                        .update();

        if (inserted == 0) {
            Existing existing =
                    jdbc.sql(
                                    """
                    SELECT id, request_sha256 FROM reconciliation_run WHERE submission_key = :key
                    """)
                            .param("key", key)
                            .query(
                                    (row, index) ->
                                            new Existing(
                                                    row.getObject("id", UUID.class),
                                                    row.getString(2)))
                            .single();
            if (!fingerprint.equals(existing.sha256())) {
                throw ApiException.conflict(
                        "SUBMISSION_KEY_REUSED",
                        "This submission key belongs to different inputs.");
            }
            return existing.id();
        }

        for (Input input : List.of(invoices, payments)) {
            jdbc.sql(
                            """
                    INSERT INTO run_input (run_id, kind, filename, sha256, content)
                    VALUES (:id, :kind, :filename, :hash, :content)
                    """)
                    .param("id", proposedId)
                    .param("kind", input.kind())
                    .param("filename", input.filename())
                    .param("hash", input.sha256())
                    .param("content", input.content())
                    .update();
        }

        UUID jobId = UUID.randomUUID();
        jdbc.sql("INSERT INTO processing_job (id, run_id, status) VALUES (:job, :run, 'QUEUED')")
                .param("job", jobId)
                .param("run", proposedId)
                .update();
        audit.append(proposedId, null, null, "workspace", "RUN_QUEUED", Map.of("jobId", jobId));
        return proposedId;
    }

    static Input read(String kind, MultipartFile file) {
        String filename = file.getOriginalFilename();
        if (filename == null
                || filename.length() > 180
                || filename.contains("/")
                || filename.contains("\\")
                || filename.chars().anyMatch(Character::isISOControl)
                || !filename.toLowerCase(Locale.ROOT).endsWith(".csv")) {
            throw ApiException.invalid(
                    "INVALID_FILENAME", "Choose a " + kind + " CSV with a valid filename.");
        }
        if (file.isEmpty() || file.getSize() > MAX_FILE_BYTES) {
            throw ApiException.invalid(
                    "INVALID_FILE_SIZE", "The " + kind + " CSV must contain 1 byte to 2 MiB.");
        }

        try {
            byte[] content = file.getBytes();
            if (StandardCharsets.UTF_8
                    .newDecoder()
                    .decode(ByteBuffer.wrap(content))
                    .chars()
                    .anyMatch(c -> c == 0)) {
                throw ApiException.invalid(
                        "INVALID_CSV", "The " + kind + " CSV contains an invalid character.");
            }
            return new Input(kind, filename, Fingerprints.sha256(content), content);
        } catch (CharacterCodingException error) {
            throw ApiException.invalid("INVALID_CSV", "The " + kind + " CSV must use UTF-8.");
        } catch (IOException error) {
            throw new ApiException(
                    HttpStatus.BAD_REQUEST,
                    "UPLOAD_UNREADABLE",
                    "The uploaded CSV could not be read.");
        }
    }

    record Input(String kind, String filename, String sha256, byte[] content) {}

    private record Existing(UUID id, String sha256) {}
}
