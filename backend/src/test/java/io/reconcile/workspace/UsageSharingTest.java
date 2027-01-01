package io.reconcile.workspace;

import static org.assertj.core.api.Assertions.assertThat;

import com.sun.net.httpserver.HttpServer;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.UUID;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

class UsageSharingTest {
    @TempDir Path folder;
    private final ObjectMapper mapper = new ObjectMapper();
    private final Clock today = Clock.fixed(Instant.parse("2027-01-01T23:59:59Z"), ZoneOffset.UTC);

    private UsageSharing sender(URI endpoint, Clock clock, String token) {
        return new UsageSharing(
                folder.resolve("Sharing.json"), clock, mapper, endpoint, token, "4.2.0-rc.1");
    }

    @Test
    void disabledBuildAndOfflineDelivery() throws Exception {
        URI offline = URI.create("http://127.0.0.1:1");
        var off = sender(offline, today, null);
        assertThat(off.activity().invite()).isFalse();
        assertThat(off.choose(new UsageSharing.Choice(true)).enabled()).isFalse();
        assertThat(folder).isEmptyDirectory();
        var enabled = sender(offline, today, "phc_test");
        enabled.choose(new UsageSharing.Choice(true));
        assertThat(enabled.activity().enabled()).isTrue();
        assertThat(Files.readString(folder.resolve("Sharing.json"))).contains("2027-01-01");
        enabled.cancel();
    }

    @Test
    void captureConsentWithdrawalAndDailyDeduplication() throws Exception {
        var requests = new LinkedBlockingQueue<JsonNode>();
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext(
                "/i/v1/analytics/events",
                exchange -> {
                    try (exchange) {
                        var headers = exchange.getRequestHeaders();
                        var payload = mapper.readTree(exchange.getRequestBody());
                        if (exchange.getRequestMethod().equals("POST")
                                && "Bearer phc_test".equals(headers.getFirst("Authorization"))
                                && "1".equals(headers.getFirst("PostHog-Attempt"))
                                && "clerklet/4.2.0-rc.1"
                                        .equals(headers.getFirst("PostHog-Sdk-Info"))
                                && headers.containsKey("PostHog-Request-Id")
                                && headers.containsKey("PostHog-Request-Timestamp"))
                            requests.add(payload);
                        exchange.sendResponseHeaders(503, -1);
                    }
                });
        server.start();
        var endpoint =
                URI.create(
                        "http://127.0.0.1:"
                                + server.getAddress().getPort()
                                + "/i/v1/analytics/events");
        var first = sender(endpoint, today, "phc_test");
        var next =
                sender(endpoint, Clock.offset(today, java.time.Duration.ofSeconds(2)), "phc_test");
        var allow = new UsageSharing.Choice(true);
        var decline = new UsageSharing.Choice(false);
        try {
            assertThat(first.activity().invite()).isTrue();
            assertThat(first.activity().invite()).isFalse();
            first.choose(decline);
            assertThat(first.activity().enabled()).isFalse();
            assertThat(requests.poll(200, TimeUnit.MILLISECONDS)).isNull();
            first.choose(allow);
            assertThat(requests).isEmpty();
            first.activity();
            var payload = requests.poll(5, TimeUnit.SECONDS);
            assertThat(payload).isNotNull();
            var event = payload.get("batch").get(0);
            String id = UUID.fromString(event.get("distinct_id").asString()).toString();
            String uuid = event.get("uuid").asString();
            assertThat(UUID.fromString(uuid).version()).isEqualTo(7);
            assertThat(payload)
                    .isEqualTo(
                            mapper.readTree(
                                    """
                    {"created_at":"2027-01-01T23:59:59.000Z","batch":[{
                    "event":"active_day","distinct_id":"%s","uuid":"%s","timestamp":"2027-01-01T00:00:00.000Z",
                    "properties":{"app_version":"4.2.0-rc.1","activity_date":"2027-01-01","$geoip_disable":true},
                    "options":{"process_person_profile":false,"disable_skew_correction":true}}]}
                    """
                                            .formatted(id, uuid)));
            first.activity();
            sender(endpoint, today, "phc_test").activity();
            assertThat(requests.poll(250, TimeUnit.MILLISECONDS)).isNull();
            next.activity();
            assertThat(requests.poll(5, TimeUnit.SECONDS).toString()).contains(id, "2027-01-02");
            next.choose(decline);
            assertThat(Files.readString(folder.resolve("Sharing.json"))).doesNotContain(id);
            next.activity();
            assertThat(requests.poll(200, TimeUnit.MILLISECONDS)).isNull();
            next.choose(allow);
            next.activity();
            assertThat(requests.poll(5, TimeUnit.SECONDS).toString()).doesNotContain(id);
        } finally {
            server.stop(0);
            first.cancel();
            next.cancel();
        }
    }
}
