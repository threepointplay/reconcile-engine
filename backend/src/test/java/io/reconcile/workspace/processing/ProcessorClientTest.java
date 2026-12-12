package io.reconcile.workspace.processing;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.Test;
import org.springframework.web.client.RestClient;
import tools.jackson.databind.ObjectMapper;

class ProcessorClientTest {

    private final ProcessorClient client =
            new ProcessorClient(RestClient.builder(), new ObjectMapper(), "http://127.0.0.1:8090");

    @Test
    void transportFailureMayRetryAndIntegrityFailureIsTerminal() {
        assertThat(client.classify(503, new byte[0]).failure().retryable()).isTrue();
        var integrity = client.classify(500, bytes("{\"code\":\"INTEGRITY_FAILURE\"}")).failure();
        assertThat(integrity.retryable()).isFalse();
        assertThat(integrity.code()).isEqualTo("INTEGRITY_FAILURE");
    }

    @Test
    void returnsStructuralInputFailureAsASeparateBusinessFacingCode() {
        var failure =
                client.classify(
                                422,
                                bytes(
                                        """
                {"code":"INVALID_INPUT","message":"invoices.csv: missing required columns: invoice_id"}
                """))
                        .failure();

        assertThat(failure.code()).isEqualTo("INVALID_INPUT");
        assertThat(failure.message()).contains("invoice_id");
        assertThat(failure.retryable()).isFalse();
    }

    private static byte[] bytes(String text) {
        return text.getBytes(StandardCharsets.UTF_8);
    }
}
