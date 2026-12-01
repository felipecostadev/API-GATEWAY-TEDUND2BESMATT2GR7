package br.edu.campusflow.gateway;

import io.jsonwebtoken.Claims;
import io.jsonwebtoken.JwtException;
import io.jsonwebtoken.Jwts;
import io.jsonwebtoken.security.Keys;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.cloud.gateway.filter.GatewayFilterChain;
import org.springframework.cloud.gateway.filter.GlobalFilter;
import org.springframework.core.Ordered;
import org.springframework.core.io.buffer.DataBuffer;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.server.reactive.ServerHttpRequest;
import org.springframework.http.server.reactive.ServerHttpResponse;
import org.springframework.stereotype.Component;
import org.springframework.util.AntPathMatcher;
import org.springframework.web.server.ServerWebExchange;
import reactor.core.publisher.Mono;

import javax.crypto.SecretKey;
import java.nio.charset.StandardCharsets;
import java.util.List;

/**
 * Filtro inicial de JWT do gateway.
 *
 * - Rotas públicas (ex.: /auth/**) passam sem token.
 * - Demais rotas exigem "Authorization: Bearer <jwt>" assinado com HS256.
 * - Cabeçalhos X-User-* vindos do cliente são sempre removidos (anti-spoofing) e, quando
 *   o token é válido, recriados a partir das claims para os microsserviços consumirem.
 *
 * Claims esperadas no token (o auth-service deve emiti-las):
 *   sub (e-mail), roles (lista: ADMIN/TEACHER/STUDENT), uid, centerId, teacherId, studentId (opcionais)
 */
@Component
public class JwtAuthenticationFilter implements GlobalFilter, Ordered {

    public static final String H_EMAIL = "X-User-Email";
    public static final String H_ID = "X-User-Id";
    public static final String H_ROLES = "X-User-Roles";
    public static final String H_CENTER = "X-Center-Id";
    public static final String H_TEACHER = "X-Teacher-Id";
    public static final String H_STUDENT = "X-Student-Id";
    private static final List<String> TRUSTED_HEADERS =
            List.of(H_EMAIL, H_ID, H_ROLES, H_CENTER, H_TEACHER, H_STUDENT);

    private final AntPathMatcher matcher = new AntPathMatcher();
    private final SecretKey key;
    private final List<String> publicPaths;

    public JwtAuthenticationFilter(@Value("${app.jwt.secret}") String secret,
                                   @Value("${app.jwt.public-paths}") List<String> publicPaths) {
        byte[] bytes = secret.getBytes(StandardCharsets.UTF_8);
        if (bytes.length < 32) {
            throw new IllegalStateException("app.jwt.secret precisa ter pelo menos 32 bytes (HS256).");
        }
        this.key = Keys.hmacShaKeyFor(bytes);
        this.publicPaths = publicPaths;
    }

    @Override
    public Mono<Void> filter(ServerWebExchange exchange, GatewayFilterChain chain) {
        ServerHttpRequest request = exchange.getRequest();

        // Pré-flight CORS nunca leva token
        if (request.getMethod() == HttpMethod.OPTIONS) {
            return chain.filter(exchange);
        }

        String path = request.getURI().getPath();

        if (isPublic(path)) {
            return chain.filter(withHeaders(exchange, null));
        }

        String auth = request.getHeaders().getFirst(HttpHeaders.AUTHORIZATION);
        if (auth == null || !auth.regionMatches(true, 0, "Bearer ", 0, 7)) {
            return unauthorized(exchange, "Entre novamente para continuar.");
        }

        Claims claims;
        try {
            claims = Jwts.parser().verifyWith(key).build()
                    .parseSignedClaims(auth.substring(7).trim()).getPayload();
        } catch (JwtException | IllegalArgumentException e) {
            return unauthorized(exchange, "Token inválido ou expirado.");
        }

        return chain.filter(withHeaders(exchange, claims));
    }

    private boolean isPublic(String path) {
        return publicPaths.stream().anyMatch(p -> matcher.match(p.trim(), path));
    }

    /** Remove cabeçalhos X-User-* do cliente e, se houver claims, injeta os confiáveis. */
    private ServerWebExchange withHeaders(ServerWebExchange exchange, Claims claims) {
        ServerHttpRequest mutated = exchange.getRequest().mutate().headers(h -> {
            TRUSTED_HEADERS.forEach(h::remove);
            if (claims == null) return;
            set(h, H_EMAIL, claims.getSubject());
            set(h, H_ID, claims.get("uid"));
            set(h, H_CENTER, claims.get("centerId"));
            set(h, H_TEACHER, claims.get("teacherId"));
            set(h, H_STUDENT, claims.get("studentId"));
            Object roles = claims.get("roles");
            if (roles instanceof List<?> list) {
                set(h, H_ROLES, String.join(",", list.stream().map(String::valueOf).toList()));
            } else {
                set(h, H_ROLES, roles);
            }
        }).build();
        return exchange.mutate().request(mutated).build();
    }

    private static void set(HttpHeaders headers, String name, Object value) {
        if (value != null) headers.set(name, String.valueOf(value));
    }

    private Mono<Void> unauthorized(ServerWebExchange exchange, String message) {
        ServerHttpResponse response = exchange.getResponse();
        response.setStatusCode(HttpStatus.UNAUTHORIZED);
        response.getHeaders().setContentType(new MediaType("application", "json", StandardCharsets.UTF_8));
        byte[] body = ("{\"message\":\"" + message + "\"}").getBytes(StandardCharsets.UTF_8);
        DataBuffer buffer = response.bufferFactory().wrap(body);
        return response.writeWith(Mono.just(buffer));
    }

    /** Roda antes dos filtros de roteamento. */
    @Override
    public int getOrder() {
        return -100;
    }
}
