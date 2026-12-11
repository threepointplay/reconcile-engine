package io.reconcile.workspace.runs;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.reconcile.workspace.api.ApiException;
import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockMultipartFile;

class RunSubmissionTest {

    @Test
    void recordsTheOriginalByteFingerprintWithoutReencoding() {
        byte[] bytes = "\ufeffid\r\n1\r\n".getBytes(StandardCharsets.UTF_8);
        var file = new MockMultipartFile("invoices", "batch.CSV", "text/csv", bytes);

        var input = RunSubmission.read("invoice", file);

        assertThat(input.content()).isEqualTo(bytes);
        assertThat(input.filename()).isEqualTo("batch.CSV");
        assertThat(input.sha256()).hasSize(64);
    }

    @Test
    void rejectsPathLikeNamesAndInvalidUtf8() {
        var path = new MockMultipartFile("invoices", "../batch.csv", "text/csv", new byte[] {1});
        var invalid =
                new MockMultipartFile(
                        "invoices", "batch.csv", "text/csv", new byte[] {(byte) 0xff});

        assertThatThrownBy(() -> RunSubmission.read("invoice", path))
                .isInstanceOf(ApiException.class)
                .hasMessageContaining("filename");
        assertThatThrownBy(() -> RunSubmission.read("invoice", invalid))
                .isInstanceOf(ApiException.class)
                .hasMessageContaining("UTF-8");
    }
}
