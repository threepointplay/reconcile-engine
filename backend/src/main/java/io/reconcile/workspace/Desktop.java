package io.reconcile.workspace;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.restclient.RestClientCustomizer;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Profile;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Controller;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.ResponseBody;
import org.springframework.web.filter.OncePerRequestFilter;
import org.springframework.web.server.ResponseStatusException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

@Controller
@Profile("desktop")
class Desktop {
    private final String instance;

    private final String session;
    private final String prefix;
    private final ObjectMapper mapper;
    private final JdbcTemplate jdbc;
    private final ConcurrentHashMap<String, CompletableFuture<JsonNode>> pending =
            new ConcurrentHashMap<>();
    private boolean paused;
    private String handoff;
    private int writers;

    Desktop(
            @Value("${clerklet.instance}") String instance,
            @Value("${clerklet.session}") String session,
            @Value("${clerklet.bridge}") String bridge,
            @Value("${clerklet.staged:false}") boolean staged,
            @Value("${clerklet.handoff:}") String handoff,
            ObjectMapper mapper,
            JdbcTemplate jdbc,
            ConfigurableApplicationContext context) {
        this.session = session;
        this.prefix = "clerklet " + bridge + " ";
        this.mapper = mapper;
        this.jdbc = jdbc;
        this.paused = staged;
        this.handoff = handoff;
        this.instance = instance;
        // Only the supervisor holds the write end. EOF initiates Spring's graceful drain.
        Thread.ofPlatform()
                .daemon()
                .name("launcher")
                .start(
                        () -> {
                            try {
                                var input =
                                        new BufferedReader(
                                                new InputStreamReader(
                                                        System.in, StandardCharsets.UTF_8));
                                for (String line; (line = input.readLine()) != null; ) {
                                    receive(line);
                                }
                            } catch (IOException disconnected) {
                                // Losing the launcher also closes this instance.
                            } finally {
                                context.close();
                            }
                        });
    }

    @GetMapping({"/workspaces/**", "/runs", "/runs/**", "/legacy", "/import"})
    String workspace() {
        return "forward:/index.html";
    }

    private void receive(String line) {
        if (line.equals("pause")) {
            System.out.println(prefix + (pause() ? "paused" : "busy"));
        } else if (line.equals("resume")) {
            synchronized (this) {
                paused = false;
            }
        } else {
            var reply = mapper.readTree(Base64.getDecoder().decode(line));
            var waiting = pending.get(reply.path("id").asString());
            if (waiting != null) waiting.complete(reply.path("result"));
        }
    }

    // Hold the same gate from the last in-flight commit through the database switch.
    private synchronized boolean pause() {
        if (paused || writers != 0) return false;
        try {
            if (Boolean.TRUE.equals(
                    jdbc.queryForObject(
                            "SELECT EXISTS (SELECT FROM processing_job WHERE status IN ('QUEUED','RUNNING'))",
                            Boolean.class))) return false;
        } catch (RuntimeException unavailable) {
            return false;
        }
        paused = true;
        return true;
    }

    record Preferences(String mode, String endpoint, String model, String apiKey) {}

    record Restore(String selection) {}

    record Request(String id, String action, Object data) {}

    @GetMapping("/api/desktop/state")
    @ResponseBody
    String state() {
        return instance;
    }

    @PostMapping("/api/desktop/preferences")
    @ResponseBody
    JsonNode preferences(
            @RequestHeader("X-Clerklet-Session") String token, @RequestBody Preferences data) {
        return request(token, "preferences", data);
    }

    @PostMapping("/api/desktop/restore")
    @ResponseBody
    JsonNode restore(@RequestHeader("X-Clerklet-Session") String token, @RequestBody Restore data) {
        return request(token, "restore", data);
    }

    @PostMapping("/api/desktop/{action:settings|backup|select|quit}")
    @ResponseBody
    JsonNode control(
            @RequestHeader("X-Clerklet-Session") String token,
            @org.springframework.web.bind.annotation.PathVariable String action) {
        return request(token, action, null);
    }

    private JsonNode request(String token, String action, Object data) {
        if (!session.equals(token)) throw new ResponseStatusException(HttpStatus.FORBIDDEN);
        var id = UUID.randomUUID().toString();
        var reply = new CompletableFuture<JsonNode>();
        synchronized (this) {
            if (paused || !pending.isEmpty())
                throw new ResponseStatusException(HttpStatus.CONFLICT);
            pending.put(id, reply);
        }
        try {
            byte[] message = mapper.writeValueAsBytes(new Request(id, action, data));
            if (message.length > 16384) throw new ResponseStatusException(HttpStatus.BAD_REQUEST);
            // Private redirected stdout only. No arguments, request payloads or keys in logs.
            System.out.println(prefix + Base64.getEncoder().encodeToString(message));
            return reply.orTimeout(30, TimeUnit.MINUTES).join();
        } finally {
            pending.remove(id);
        }
    }

    @Bean
    RestClientCustomizer processorAccess(
            @Value("${clerklet.processor.key}") String key,
            @Value("${reconcile.processor-url}") String processor) {
        return builder ->
                builder.requestInterceptor(
                        (request, body, next) -> {
                            if (request.getURI().toString().startsWith(processor + "/")) {
                                request.getHeaders().setBearerAuth(key);
                            }
                            return next.execute(request, body);
                        });
    }

    // A restored database gets its own port. Permit just the initiating tab's
    // one-time top-level navigation from the previous loopback origin.
    private synchronized boolean restoredDocument(HttpServletRequest request) {
        if (handoff.isEmpty()
                || !"GET".equals(request.getMethod())
                || !"/".equals(request.getRequestURI())
                || !"same-site".equals(request.getHeader("Sec-Fetch-Site"))
                || !"navigate".equals(request.getHeader("Sec-Fetch-Mode"))
                || !"document".equals(request.getHeader("Sec-Fetch-Dest"))
                || !("handoff=" + handoff).equals(request.getQueryString())) return false;
        handoff = "";
        return true;
    }

    @Bean
    @Order(Ordered.HIGHEST_PRECEDENCE)
    OncePerRequestFilter desktopBoundary() {
        return new OncePerRequestFilter() {
            @Override
            protected void doFilterInternal(
                    HttpServletRequest request, HttpServletResponse response, FilterChain chain)
                    throws IOException, ServletException {
                String host = "127.0.0.1:" + request.getLocalPort();
                String origin = request.getHeader("Origin");
                String site = request.getHeader("Sec-Fetch-Site");
                boolean read =
                        "GET".equals(request.getMethod()) || "HEAD".equals(request.getMethod());
                if (!host.equals(request.getHeader("Host"))
                        || ((origin != null || !read) && !("http://" + host).equals(origin))
                        || (site != null
                                && !site.equals("same-origin")
                                && !site.equals("none")
                                && !restoredDocument(request))) {
                    response.setStatus(403);
                    return;
                }
                response.setHeader("X-Frame-Options", "DENY");
                response.setHeader("Referrer-Policy", "no-referrer");
                response.setHeader("X-Content-Type-Options", "nosniff");
                response.setHeader("Cache-Control", "no-store");
                response.setHeader(
                        "Content-Security-Policy",
                        "default-src 'self'; style-src 'self' 'unsafe-inline'; img-src 'self' data:; frame-ancestors 'none'; object-src 'none'; base-uri 'self'; form-action 'self'");
                response.setHeader("X-Clerklet-Instance", instance);
                boolean write = !read && !request.getRequestURI().startsWith("/api/desktop/");
                synchronized (Desktop.this) {
                    if (paused && !read) {
                        response.setStatus(409);
                        return;
                    }
                    if (write) writers++;
                }
                try {
                    chain.doFilter(request, response);
                } finally {
                    synchronized (Desktop.this) {
                        if (write) writers--;
                    }
                }
            }
        };
    }
}
