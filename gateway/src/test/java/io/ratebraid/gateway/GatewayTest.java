package io.ratebraid.gateway;

import com.sun.net.httpserver.HttpServer;
import io.ratebraid.api.ConservedOwner;
import jakarta.servlet.http.HttpServletRequest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.web.servlet.context.ServletWebServerApplicationContext;

import java.lang.reflect.Proxy;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.Principal;
import java.time.Duration;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class GatewayTest {
    @Test
    void trustedClassRequiresBothPrincipalAndRole(@TempDir Path state) throws Exception {
        assertThrows(IllegalArgumentException.class, () -> new Gateway().owner(state, 1, false, true));
        try (var owner = new Gateway().owner(state, 1, true, false)) {
            for (boolean principal : new boolean[]{true, false}) {
                for (boolean role : new boolean[]{true, false}) {
                    var request = (HttpServletRequest) Proxy.newProxyInstance(getClass().getClassLoader(),
                            new Class<?>[]{HttpServletRequest.class},
                            (proxy, method, args) -> switch (method.getName()) {
                                case "getRemoteAddr" -> "192.0.2.1";
                                case "getUserPrincipal" -> principal ? (Principal) () -> "test" : null;
                                case "isUserInRole" -> role && "CHECKOUT_VERIFIED".equals(args[0]);
                                case "getHeader" -> "verified";
                                default -> throw new AssertionError(method);
                            });
                    assertTrue(Gateway.context(request, false).attributes().isEmpty());
                    var ctx = Gateway.context(request, true);
                    assertEquals(principal && role ? "verified" : "anonymous", ctx.attributes().get("trustedClass"));
                    assertTrue(owner.checkNanos(ctx) < Long.MAX_VALUE);
                }
            }
        }
    }

    @Test
    void liveTrafficAndRecovery(@TempDir Path state) throws Exception {
        Path file = state.resolve("mode");
        Files.writeString(file, "SHADOW");
        var calls = new AtomicInteger();
        var status = new AtomicInteger(204);
        var backend = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 8);
        backend.createContext("/work", exchange -> {
            calls.incrementAndGet();
            exchange.sendResponseHeaders(status.get(), -1);
            exchange.close();
        });
        backend.start();
        try (var app = (ServletWebServerApplicationContext) SpringApplication.run(Gateway.class,
                "--gateway.upstream=http://127.0.0.1:" + backend.getAddress().getPort() + "/work",
                "--server.port=0", "--gateway.state=" + state, "--gateway.generation=1")) {
            var gate = app.getBean(Gateway.Admission.class);
            var http = HttpClient.newHttpClient();
            var uri = URI.create("http://127.0.0.1:" + app.getWebServer().getPort());
            var post = HttpRequest.newBuilder(uri.resolve("/checkout")).timeout(Duration.ofSeconds(5))
                    .POST(HttpRequest.BodyPublishers.noBody());
            var body = HttpResponse.BodyHandlers.ofString();
            assertEquals(204, http.send(post.build(), body).statusCode());
            assertEquals(1L, gate.metrics().get("wouldReject"));
            Files.writeString(file, "ENFORCE");
            gate.reload();
            boolean allowed = false;
            boolean denied = false;
            Thread.sleep(450);
            for (int i = 1; i <= 12; i++) {
                var response = http.send(post.setHeader("X-Forwarded-For", "192.0.2." + i).build(), body);
                if (response.statusCode() == 429) {
                    denied = true;
                    assertEquals("1", response.headers().firstValue("Retry-After").orElseThrow());
                    assertEquals("no-store", response.headers().firstValue("Cache-Control").orElseThrow());
                } else {
                    assertEquals(204, response.statusCode());
                    allowed = true;
                }
            }
            assertTrue(allowed && denied);
            assertEquals(gate.metrics().get("completed"), (long) calls.get());
            Files.writeString(file, "invalid");
            gate.reload();
            assertEquals(503, http.send(post.build(), body).statusCode());
            Files.writeString(file, "BYPASS");
            gate.reload();
            assertEquals(204, http.send(post.build(), body).statusCode());
            var owner = app.getBean(ConservedOwner.class);
            status.set(500);
            assertEquals(502, http.send(post.build(), body).statusCode());
            assertEquals(1L, gate.metrics().get("downstreamFailures"));
            int previous = calls.get();
            Files.writeString(file, "ENFORCE");
            gate.reload();
            owner.close();
            assertEquals(503, http.send(post.build(), body).statusCode());
            var metrics = http.send(HttpRequest.newBuilder(uri.resolve("/metrics")).build(), body);
            assertEquals(200, metrics.statusCode());
            assertTrue(metrics.body().contains("\"unavailable\":2"));
            assertEquals(previous, calls.get());
        } finally {
            backend.stop(0);
        }
    }
}
