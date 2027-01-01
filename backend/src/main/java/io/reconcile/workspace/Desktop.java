package io.reconcile.workspace;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.restclient.RestClientCustomizer;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Profile;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Controller;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.ResponseBody;
import org.springframework.web.filter.OncePerRequestFilter;

@Controller
@Profile("desktop")
class Desktop {
    private final String instance;

    Desktop(
            @Value("${clerklet.instance}") String instance,
            ConfigurableApplicationContext context) {
        this.instance = instance;
        // Only the launcher holds the write end. There is no browser shutdown endpoint.
        Thread.ofPlatform()
                .daemon()
                .name("launcher")
                .start(
                        () -> {
                            try {
                                System.in.read();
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

    @PostMapping("/api/desktop/settings")
    @ResponseBody
    void settings() {
        System.out.println("settings " + instance);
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
                        || (site != null && !site.equals("same-origin") && !site.equals("none"))) {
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
                chain.doFilter(request, response);
            }
        };
    }
}
