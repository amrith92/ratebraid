package io.ratebraid.gateway;

import io.ratebraid.api.ConservedOwner;
import io.ratebraid.api.Ratebraid;
import io.ratebraid.core.adaptive.StaticQuotaPlan;
import io.ratebraid.core.policy.PolicyCompiler;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.context.annotation.Bean;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseEntity;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RestController;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Map;
import java.util.concurrent.Semaphore;
import java.util.concurrent.atomic.LongAdder;
import java.util.function.ToLongFunction;

@SpringBootApplication
@EnableScheduling
public class Gateway {
    public static void main(String[] args) {
        SpringApplication.run(Gateway.class, args);
    }

    @Bean(destroyMethod = "close")
    ConservedOwner owner(@Value("${gateway.state}") Path state,
                         @Value("${gateway.generation}") long generation,
                         @Value("${gateway.reserve-verified:false}") boolean reserve,
                         @Value("${gateway.reclaim-refill:false}") boolean reclaim) throws IOException {
        if (reclaim && !reserve) {
            throw new IllegalArgumentException("reclaim-refill requires reserve-verified");
        }
        String policy = reclaim ? "/reclaimed.yaml" : reserve ? "/reserved.yaml" : "/limits.yaml";
        try (var stream = Gateway.class.getResourceAsStream(policy)) {
            return ConservedOwner.open(state, "checkout", generation,
                    StaticQuotaPlan.weighted(Map.of("checkout", 1L)), PolicyCompiler.fromYaml(stream));
        }
    }

    @Bean
    Runnable checkout(@Value("${gateway.upstream}") URI endpoint) {
        var client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(1))
                .followRedirects(HttpClient.Redirect.NEVER).build();
        var request = HttpRequest.newBuilder(endpoint).timeout(Duration.ofSeconds(2))
                .POST(HttpRequest.BodyPublishers.noBody()).build();
        var slots = new Semaphore(32);
        return () -> {
            if (!slots.tryAcquire()) {
                throw new IllegalStateException("upstream saturated");
            }
            try {
                // The reference contract requires a bodyless success. Close without draining an untrusted body.
                var response = client.send(request, HttpResponse.BodyHandlers.ofInputStream());
                try (var body = response.body()) {
                    if (response.statusCode() != 204) {
                        throw new IllegalStateException("upstream failed");
                    }
                }
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new IllegalStateException(e);
            } catch (IOException e) {
                throw new IllegalStateException(e);
            } finally {
                slots.release();
            }
        };
    }

    private static final Map<String, String> VERIFIED = Map.of("trustedClass", "verified");
    private static final Map<String, String> ANONYMOUS = Map.of("trustedClass", "anonymous");

    private record Context(String ip, String route, Map<String, String> attributes)
            implements Ratebraid.RequestContext {
    }

    static Ratebraid.RequestContext context(HttpServletRequest request, boolean reserve) {
        boolean verified = reserve && request.getUserPrincipal() != null && request.isUserInRole("CHECKOUT_VERIFIED");
        return new Context(request.getRemoteAddr(), "/checkout",
                reserve ? (verified ? VERIFIED : ANONYMOUS) : Map.of());
    }

    @RestController
    static class Admission {
        enum Mode {
            SHADOW, ENFORCE, BYPASS, UNAVAILABLE
        }

        private final ConservedOwner owner;
        private final ToLongFunction<Ratebraid.RequestContext> check;
        private final boolean reserve;
        private final Path control;
        private final Runnable checkout;
        private final LongAdder offered = new LongAdder();
        private final LongAdder rejected = new LongAdder();
        private final LongAdder wouldReject = new LongAdder();
        private final LongAdder bypassed = new LongAdder();
        private final LongAdder unavailable = new LongAdder();
        private final LongAdder failed = new LongAdder();
        private final LongAdder completed = new LongAdder();
        private final LongAdder nanos = new LongAdder();
        private volatile Mode mode = Mode.UNAVAILABLE;

        @Autowired
        Admission(ConservedOwner owner, @Value("${gateway.state}") Path state, Runnable checkout,
                  @Value("${gateway.reserve-verified:false}") boolean reserve) {
            this(owner, state, checkout, reserve, owner::checkNanos);
        }

        Admission(ConservedOwner owner, Path state, Runnable checkout, boolean reserve,
                  ToLongFunction<Ratebraid.RequestContext> check) {
            this.reserve = reserve;
            this.check = check;
            this.owner = owner;
            this.control = state.resolve("mode");
            this.checkout = checkout;
            reload();
        }

        @Scheduled(fixedDelay = 1000)
        void reload() {
            try {
                mode = Mode.valueOf(Files.readString(control).strip());
            } catch (IOException | IllegalArgumentException ex) {
                mode = Mode.UNAVAILABLE;
            }
        }

        @PostMapping("/checkout")
        ResponseEntity<Void> post(HttpServletRequest request) {
            offered.increment();
            Mode current = mode;
            if (current == Mode.BYPASS) {
                bypassed.increment();
            } else {
                if (current == Mode.UNAVAILABLE) {
                    return unavailable();
                }
                long start = System.nanoTime();
                long retry;
                try {
                    retry = check.applyAsLong(context(request, reserve));
                } catch (RuntimeException ex) {
                    return unavailable();
                } finally {
                    nanos.add(System.nanoTime() - start);
                }
                if (retry == Long.MAX_VALUE) {
                    return unavailable();
                }
                if (retry > 0) {
                    if (current == Mode.ENFORCE) {
                        rejected.increment();
                        return ResponseEntity.status(429).cacheControl(CacheControl.noStore())
                                .header(HttpHeaders.RETRY_AFTER, Long.toString(1 + (retry - 1) / 1_000_000_000L))
                                .build();
                    }
                    wouldReject.increment();
                }
            }
            try {
                checkout.run();
                completed.increment();
                return ResponseEntity.noContent().build();
            } catch (RuntimeException ex) {
                failed.increment();
                return ResponseEntity.status(502).build();
            }
        }

        private ResponseEntity<Void> unavailable() {
            unavailable.increment();
            return ResponseEntity.status(503).cacheControl(CacheControl.noStore()).build();
        }

        @GetMapping("/metrics")
        Map<String, Object> metrics() {
            return Map.of("mode", mode, "active", owner.active(), "offered", offered.sum(),
                    "wouldReject", wouldReject.sum(), "rejected", rejected.sum(), "bypassed", bypassed.sum(),
                    "unavailable", unavailable.sum(), "downstreamFailures", failed.sum(),
                    "completed", completed.sum(), "admissionNanos", nanos.sum());
        }
    }
}
