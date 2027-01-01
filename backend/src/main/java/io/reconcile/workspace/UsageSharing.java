package io.reconcile.workspace;

import jakarta.annotation.PreDestroy;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeFormatterBuilder;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Profile;
import org.springframework.web.bind.annotation.*;
import tools.jackson.databind.ObjectMapper;

@RestController
@Profile("desktop")
@RequestMapping("/api/desktop")
class UsageSharing {
    private static final DateTimeFormatter TIME =
            new DateTimeFormatterBuilder().appendInstant(3).toFormatter();
    private final Path state;
    private final Clock clock;
    private final ObjectMapper json;
    private final URI endpoint;
    private final String token;
    private final String version;
    private CompletableFuture<?> pending;
    private HttpClient client;

    record Status(boolean enabled, boolean invite) {}

    record Choice(boolean enabled) {}

    record Consent(UUID installation, LocalDate lastAttempt) {}

    @Autowired
    UsageSharing(ObjectMapper json) {
        this(
                Path.of("Sharing.json"),
                Clock.systemUTC(),
                json,
                "eu".equals(System.getenv("CLERKLET_REGION"))
                        ? URI.create("https://eu.i.posthog.com/i/v1/analytics/events")
                        : URI.create("https://us.i.posthog.com/i/v1/analytics/events"),
                System.getenv("CLERKLET_TOKEN"),
                System.getenv("CLERKLET_VERSION"));
    }

    UsageSharing(
            Path state,
            Clock clock,
            ObjectMapper json,
            URI endpoint,
            String token,
            String version) {
        this.state = state;
        this.clock = clock;
        this.json = json;
        this.endpoint = endpoint;
        this.token = token;
        this.version = version;
    }

    private boolean configured() {
        return token != null && token.matches("phc_[a-zA-Z0-9]+") && version != null;
    }

    private Consent read() throws IOException {
        if (Files.notExists(state)) return null;
        return json.readValue(Files.readAllBytes(state), Consent.class);
    }

    private void save(Consent consent) throws IOException {
        Path temporary = state.resolveSibling("Sharing.tmp");
        Files.write(temporary, json.writeValueAsBytes(consent));
        Files.move(
                temporary,
                state,
                StandardCopyOption.ATOMIC_MOVE,
                StandardCopyOption.REPLACE_EXISTING);
    }

    @GetMapping("/sharing")
    synchronized Status status() throws IOException {
        Consent consent = configured() ? read() : null;
        return new Status(consent != null && consent.installation() != null, false);
    }

    @PostMapping("/sharing")
    synchronized Status choose(@RequestBody Choice choice) throws IOException {
        if (!configured()) return new Status(false, false);
        if (!choice.enabled()) {
            cancel();
            save(new Consent(null, null));
        } else if (!status().enabled()) {
            save(new Consent(UUID.randomUUID(), null));
        }
        return new Status(choice.enabled(), false);
    }

    @PostMapping("/activity")
    synchronized Status activity() {
        if (!configured()) return new Status(false, false);
        try {
            Consent consent = read();
            if (consent == null) {
                // Remember displaying the invitation even when the user simply leaves.
                save(new Consent(null, null));
                return new Status(false, true);
            }
            if (consent.installation() == null) return new Status(false, false);
            Instant now = clock.instant();
            LocalDate day = LocalDate.ofInstant(now, ZoneOffset.UTC);
            if (consent.lastAttempt() == null || day.isAfter(consent.lastAttempt())) {
                // Reserve the day first, including across restarts. Drop failures and never
                // backfill.
                save(new Consent(consent.installation(), day));
                send(consent.installation(), day, now);
            }
            return new Status(true, false);
        } catch (IOException | RuntimeException unavailable) {
            return new Status(false, false);
        }
    }

    private void send(UUID installation, LocalDate day, Instant now) {
        if (client == null)
            client =
                    HttpClient.newBuilder()
                            .connectTimeout(Duration.ofSeconds(2))
                            .proxy(HttpClient.Builder.NO_PROXY)
                            .build();
        UUID random = UUID.randomUUID();
        UUID eventId =
                new UUID(
                        (now.toEpochMilli() << 16)
                                | 0x7000L
                                | (random.getMostSignificantBits() & 0xfffL),
                        random.getLeastSignificantBits());
        String time = TIME.format(now);
        var event =
                Map.of(
                        "event",
                        "active_day",
                        "uuid",
                        eventId,
                        "distinct_id",
                        installation,
                        "timestamp",
                        TIME.format(day.atStartOfDay(ZoneOffset.UTC)),
                        "options",
                        Map.of("process_person_profile", false, "disable_skew_correction", true),
                        "properties",
                        Map.of(
                                "app_version",
                                version,
                                "activity_date",
                                day,
                                "$geoip_disable",
                                true));
        var request =
                HttpRequest.newBuilder(endpoint)
                        .timeout(Duration.ofSeconds(4))
                        .header("Content-Type", "application/json")
                        .header("Authorization", "Bearer " + token)
                        .header("User-Agent", "Clerklet/" + version)
                        .header("PostHog-Sdk-Info", "clerklet/" + version)
                        .header("PostHog-Request-Id", UUID.randomUUID().toString())
                        .header("PostHog-Request-Timestamp", time)
                        .header("PostHog-Attempt", "1")
                        .POST(
                                HttpRequest.BodyPublishers.ofByteArray(
                                        json.writeValueAsBytes(
                                                Map.of(
                                                        "created_at",
                                                        time,
                                                        "batch",
                                                        java.util.List.of(event)))))
                        .build();
        pending = client.sendAsync(request, HttpResponse.BodyHandlers.discarding());
    }

    @PreDestroy
    synchronized void cancel() {
        if (pending != null) pending.cancel(true);
        pending = null;
        if (client != null) client.shutdownNow();
        client = null;
    }
}
