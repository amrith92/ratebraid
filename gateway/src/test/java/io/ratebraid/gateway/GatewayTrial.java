package io.ratebraid.gateway;

import com.sun.management.ThreadMXBean;
import com.sun.net.httpserver.HttpServer;
import io.github.bucket4j.Bucket;
import io.github.resilience4j.ratelimiter.RateLimiter;
import io.github.resilience4j.ratelimiter.RateLimiterConfig;
import io.ratebraid.api.ConservedOwner;
import io.ratebraid.api.Ratebraid;
import io.ratebraid.core.RatebraidLimiter;
import io.ratebraid.core.policy.LimitPolicy;
import jakarta.servlet.Filter;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletRequestWrapper;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.web.servlet.context.ServletWebServerApplicationContext;
import org.springframework.context.annotation.Bean;

import java.io.IOException;
import java.lang.management.ManagementFactory;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.Principal;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.atomic.LongAdder;
import java.util.function.LongSupplier;
import java.util.function.ToLongFunction;

/** Test-classpath only. No HTTP endpoint selects the algorithm or claims a traffic class. */
@EnableAutoConfiguration
public class GatewayTrial {
    private static final ThreadMXBean ALLOCATION = (ThreadMXBean) ManagementFactory.getThreadMXBean();
    private final LongAdder bytes = new LongAdder();
    private final LongAdder attempts = new LongAdder();
    private volatile ToLongFunction<Ratebraid.RequestContext> policy;

    @Bean(destroyMethod = "close")
    ConservedOwner owner(@Value("${gateway.state}") Path state) throws IOException {
        return new Gateway().owner(state, 1, false, false);
    }

    // No production component scan or HTTP header can activate this test fixture.
    @Bean
    Filter fixtureRole() {
        return (request, response, chain) -> {
            var http = (HttpServletRequest) request;
            if (!http.getRemoteAddr().startsWith("127.1.")) {
                chain.doFilter(request, response);
                return;
            }
            chain.doFilter(new HttpServletRequestWrapper(http) {
                @Override
                public Principal getUserPrincipal() {
                    return () -> "fixture";
                }

                @Override
                public boolean isUserInRole(String role) {
                    return "CHECKOUT_VERIFIED".equals(role);
                }
            }, response);
        };
    }

    @Bean
    Gateway.Admission controller(ConservedOwner owner, @Value("${gateway.state}") Path state,
                                 @Value("${gateway.upstream}") URI endpoint) {
        policy = owner::checkNanos;
        return new Gateway.Admission(owner, state, new Gateway().checkout(endpoint), true, context -> {
            long before = ALLOCATION.getCurrentThreadAllocatedBytes();
            long result = policy.applyAsLong(context);
            bytes.add(ALLOCATION.getCurrentThreadAllocatedBytes() - before);
            attempts.increment();
            return result;
        });
    }

    private static LongSupplier gate(String engine, int rate) {
        int burst = rate / 10;
        return switch (engine) {
            case "atomic" -> Ratebraid.pinned(rate, Duration.ofSeconds(1), burst, false)::checkNanos;
            case "locked" -> {
                var budget = RatebraidLimiter.builder().withPolicies(List.of()).withConservationLedger()
                        .build().bindPinned(new LimitPolicy("route", rate, burst, 1), 1);
                yield () -> budget.checkNanos(1, System.nanoTime());
            }
            case "bucket4j" -> {
                var bucket = Bucket.builder().withNanosecondPrecision()
                        .addLimit(b -> b.capacity(burst).refillGreedy(rate, Duration.ofSeconds(1))).build();
                yield () -> bucket.tryConsume(1) ? 0L : 1L;
            }
            case "resilience4j" -> {
                var limiter = RateLimiter.of("route", RateLimiterConfig.custom().limitForPeriod(burst)
                        .limitRefreshPeriod(Duration.ofMillis(100)).timeoutDuration(Duration.ZERO).build());
                yield () -> limiter.acquirePermission() ? 0L : 1L;
            }
            default -> throw new IllegalArgumentException(engine);
        };
    }

    private void select(String engine, boolean split, ConservedOwner owner) {
        if (engine.equals("reference")) {
            policy = owner::checkNanos;
        } else {
            var common = gate(engine, split ? 50 : 100);
            var good = split ? gate(engine, 50) : common;
            // Linux loopback fixture only. Never use these labels for real authentication.
            policy = ctx -> ("verified".equals(ctx.attributes().get("trustedClass")) ? good : common).getAsLong();
        }
        bytes.reset();
        attempts.reset();
    }

    public static void main(String[] args) throws Exception {
        var out = Path.of(args[0]);
        if (!ALLOCATION.isThreadAllocatedMemorySupported() || !ALLOCATION.isThreadAllocatedMemoryEnabled()) {
            throw new IllegalStateException("enable thread allocation measurement");
        }
        Files.createDirectories(out);
        var state = Files.createTempDirectory(out, "owner-");
        Files.writeString(state.resolve("mode"), "ENFORCE");
        var backend = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 32);
        var completed = new LongAdder();
        backend.createContext("/work", exchange -> {
            completed.increment();
            exchange.sendResponseHeaders(204, -1);
            exchange.close();
        });
        backend.start();
        var fixedDir = Files.createDirectory(state.resolve("reserved"));
        var reclaimDir = Files.createDirectory(state.resolve("reclaimed"));
        try (var reserved = new Gateway().owner(fixedDir, 1, true, false);
             var reclaimed = new Gateway().owner(reclaimDir, 1, true, true);
             var app = (ServletWebServerApplicationContext) SpringApplication.run(GatewayTrial.class,
                "--gateway.upstream=http://127.0.0.1:" + backend.getAddress().getPort() + "/work",
                "--server.port=0", "--server.address=127.0.0.1", "--gateway.state=" + state)) {
            var trial = app.getBean(GatewayTrial.class);
            var owner = app.getBean(ConservedOwner.class);
            var cases = List.of("atomic", "locked", "bucket4j", "resilience4j", "reference",
                    "atomic-split", "locked-split", "bucket4j-split", "resilience4j-split", "reference-split",
                    "reference-reclaim");
            try (var report = Files.newBufferedWriter(out.resolve("server.csv"))) {
                report.write("block,engine,attempts,upstream,admissionBytes\n");
                for (int block = -1; block < 5; block++) {
                    for (int pos = 0; pos < (block < 0 ? 1 : cases.size()); pos++) {
                        String name = block < 0 ? "reference" : cases.get((pos + 2 * block) % cases.size());
                        trial.select(name.split("-")[0], name.endsWith("-split"),
                                name.equals("reference-reclaim") ? reclaimed
                                        : name.equals("reference-split") ? reserved : owner);
                        completed.reset();
                        String id = block + "-" + name;
                        var load = new ProcessBuilder("python3", "trial.py", "" + app.getWebServer().getPort(),
                                out.resolve(id + ".csv").toString(), "5", "" + block).inheritIO().start();
                        if (load.waitFor() != 0 || trial.attempts.sum() != 2200 || trial.bytes.sum() < 0) {
                            throw new IllegalStateException("incomplete trial " + id);
                        }
                        report.write(block + "," + name + "," + trial.attempts.sum() + "," + completed.sum()
                                + "," + trial.bytes.sum() + "\n");
                        report.flush();
                        System.out.println("Completed " + id);
                    }
                }
            }
        } finally {
            backend.stop(0);
        }
    }
}
