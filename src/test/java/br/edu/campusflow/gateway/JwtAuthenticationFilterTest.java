package br.edu.campusflow.gateway;

import io.jsonwebtoken.Jwts;
import io.jsonwebtoken.security.Keys;
import org.junit.jupiter.api.Test;
import org.springframework.cloud.gateway.filter.GatewayFilterChain;
import org.springframework.http.HttpStatus;
import org.springframework.mock.http.server.reactive.MockServerHttpRequest;
import org.springframework.mock.web.server.MockServerWebExchange;
import org.springframework.web.server.ServerWebExchange;
import reactor.core.publisher.Mono;

import java.nio.charset.StandardCharsets;
import java.util.Date;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;

class JwtAuthenticationFilterTest {

    private static final String SECRET = "test-secret-with-at-least-32-bytes-long!!";
    private final JwtAuthenticationFilter filter =
            new JwtAuthenticationFilter(SECRET, List.of("/auth/login", "/actuator/health"));

    private String token(long ttlMs) {
        return Jwts.builder()
                .subject("ana@campus.edu")
                .claim("uid", 7)
                .claim("roles", List.of("TEACHER", "STUDENT"))
                .claim("centerId", 3)
                .expiration(new Date(System.currentTimeMillis() + ttlMs))
                .signWith(Keys.hmacShaKeyFor(SECRET.getBytes(StandardCharsets.UTF_8)))
                .compact();
    }

    private AtomicReference<ServerWebExchange> run(MockServerHttpRequest.BaseBuilder<?> req, MockServerWebExchange[] out) {
        var passed = new AtomicReference<ServerWebExchange>();
        GatewayFilterChain chain = ex -> {
            passed.set(ex);
            return Mono.empty();
        };
        out[0] = MockServerWebExchange.from(req);
        filter.filter(out[0], chain).block();
        return passed;
    }

    @Test
    void rejectsMissingToken() {
        var ex = new MockServerWebExchange[1];
        var passed = run(MockServerHttpRequest.get("/requests"), ex);
        assertNull(passed.get());
        assertEquals(HttpStatus.UNAUTHORIZED, ex[0].getResponse().getStatusCode());
    }

    @Test
    void rejectsExpiredToken() {
        var ex = new MockServerWebExchange[1];
        var passed = run(MockServerHttpRequest.get("/requests").header("Authorization", "Bearer " + token(-60_000)), ex);
        assertNull(passed.get());
        assertEquals(HttpStatus.UNAUTHORIZED, ex[0].getResponse().getStatusCode());
    }

    @Test
    void validTokenForwardsIdentityHeaders() {
        var ex = new MockServerWebExchange[1];
        var passed = run(MockServerHttpRequest.get("/requests").header("Authorization", "Bearer " + token(60_000)), ex);
        var h = passed.get().getRequest().getHeaders();
        assertEquals("ana@campus.edu", h.getFirst("X-User-Email"));
        assertEquals("TEACHER,STUDENT", h.getFirst("X-User-Roles"));
        assertEquals("3", h.getFirst("X-Center-Id"));
    }

    @Test
    void stripsSpoofedHeadersEvenOnPublicPath() {
        var ex = new MockServerWebExchange[1];
        var passed = run(MockServerHttpRequest.post("/auth/login").header("X-User-Roles", "ADMIN"), ex);
        assertNotNull(passed.get());
        assertNull(passed.get().getRequest().getHeaders().getFirst("X-User-Roles"));
    }

    @Test
    void spoofedHeadersAreReplacedByTokenClaims() {
        var ex = new MockServerWebExchange[1];
        var passed = run(MockServerHttpRequest.get("/reports/student")
                .header("X-User-Roles", "ADMIN")
                .header("Authorization", "Bearer " + token(60_000)), ex);
        assertEquals("TEACHER,STUDENT", passed.get().getRequest().getHeaders().getFirst("X-User-Roles"));
    }
}
