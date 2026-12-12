package io.reconcile.workspace.processing;

import io.reconcile.workspace.persistence.Fingerprints;
import io.reconcile.workspace.processing.ProcessingContract.Received;
import io.reconcile.workspace.processing.ProcessingContract.Request;
import io.reconcile.workspace.processing.ProcessingContract.Result;
import java.time.Duration;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.MediaType;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClient;
import tools.jackson.core.JacksonException;
import tools.jackson.core.StreamReadFeature;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.ObjectReader;

/** Private processor transport. Only the configured endpoint can receive import bytes. */
@Component
public class ProcessorClient {

    private final RestClient client;
    private final ObjectMapper mapper;
    private final ObjectReader resultReader;

    public ProcessorClient(
            RestClient.Builder builder,
            ObjectMapper mapper,
            @Value("${reconcile.processor-url}") String processorUrl) {
        SimpleClientHttpRequestFactory factory = new SimpleClientHttpRequestFactory();
        factory.setConnectTimeout(Duration.ofSeconds(5));
        factory.setReadTimeout(Duration.ofSeconds(145));

        this.client = builder.baseUrl(processorUrl).requestFactory(factory).build();
        this.mapper = mapper;
        this.resultReader =
                mapper.readerFor(Result.class)
                        .with(StreamReadFeature.STRICT_DUPLICATE_DETECTION)
                        .with(DeserializationFeature.FAIL_ON_MISSING_CREATOR_PROPERTIES)
                        .with(DeserializationFeature.FAIL_ON_NULL_FOR_PRIMITIVES)
                        .with(DeserializationFeature.FAIL_ON_TRAILING_TOKENS);
    }

    /** Returns a bounded result and the digest of the exact response bytes. */
    public Received process(Request request) {
        try {
            return client.post()
                    .uri("/internal/v1/reconciliations")
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(request)
                    .exchange(
                            (sent, response) -> {
                                int status = response.getStatusCode().value();
                                if (status != 200) {
                                    throw classify(status, response.getBody().readNBytes(2048));
                                }
                                byte[] bytes =
                                        response.getBody()
                                                .readNBytes(
                                                        ProcessingContract.MAX_RESULT_BYTES + 1);
                                if (bytes.length > ProcessingContract.MAX_RESULT_BYTES) {
                                    throw ProcessingException.invalidResult();
                                }
                                try {
                                    Result result = resultReader.readValue(bytes);
                                    return new Received(result, Fingerprints.sha256(bytes));
                                } catch (JacksonException error) {
                                    throw ProcessingException.invalidResult();
                                }
                            });
        } catch (ResourceAccessException error) {
            throw new ProcessingException(
                    "PROCESSOR_UNAVAILABLE", "The processing service could not be reached.", true);
        }
    }

    ProcessingException classify(int status, byte[] body) {
        JsonNode error;
        try {
            error = mapper.readTree(body);
        } catch (JacksonException ignored) {
            error = null;
        }
        String code = error == null ? "" : error.path("code").asText();
        if (status == 422 && code.equals("INVALID_INPUT")) {
            String message = error.path("message").asText("CSV validation failed.");
            return new ProcessingException(
                    "INVALID_INPUT", message.substring(0, Math.min(300, message.length())), false);
        }
        if (status == 500 && code.equals("INTEGRITY_FAILURE")) {
            return new ProcessingException(
                    code, "The deterministic financial controls failed.", false);
        }
        if (status == 429 || status >= 500) {
            return new ProcessingException(
                    "PROCESSOR_UNAVAILABLE",
                    "The processing service could not complete the attempt.",
                    true);
        }
        return new ProcessingException(
                "PROCESSOR_CONTRACT",
                "The processing service rejected the request contract.",
                false);
    }
}
