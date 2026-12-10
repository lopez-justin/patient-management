package com.patientmanagement.apigateway.config;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.ApplicationContext;
import org.springframework.http.HttpHeaders;
import org.springframework.security.oauth2.jwt.BadJwtException;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.ReactiveJwtDecoder;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.reactive.server.WebTestClient;
import reactor.core.publisher.Mono;

import java.time.Instant;
import java.util.List;

import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.reactive.server.SecurityMockServerConfigurers.springSecurity;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "app.jwt.jwks-uri=http://localhost:9999/.well-known/jwks.json",
        "app.jwt.issuer=auth-service",
        "spring.cloud.gateway.server.webflux.routes[0].id=patients",
        "spring.cloud.gateway.server.webflux.routes[0].uri=http://localhost:9999",
        "spring.cloud.gateway.server.webflux.routes[0].predicates[0]=Path=/api/v1/patients/**",
        "spring.cloud.gateway.server.webflux.routes[1].id=auth",
        "spring.cloud.gateway.server.webflux.routes[1].uri=http://localhost:9999",
        "spring.cloud.gateway.server.webflux.routes[1].predicates[0]=Path=/api/v1/auth/**"
})
class SecurityConfigTest {

    @Autowired
    private ApplicationContext context;

    @MockitoBean
    private ReactiveJwtDecoder jwtDecoder;

    @Test
    void rejectsPatientsWithoutToken() {
        client().get().uri("/api/v1/patients")
                .exchange()
                .expectStatus().isUnauthorized();
    }

    @Test
    void rejectsInvalidToken() {
        when(jwtDecoder.decode(anyString())).thenReturn(Mono.error(new BadJwtException("bad token")));

        client().get().uri("/api/v1/patients")
                .header(HttpHeaders.AUTHORIZATION, "Bearer bad")
                .exchange()
                .expectStatus().isUnauthorized();
    }

    @Test
    void allowsPatientsForStaffToken() {
        when(jwtDecoder.decode("good")).thenReturn(Mono.just(jwt("STAFF")));

        client().get().uri("/api/v1/patients")
                .header(HttpHeaders.AUTHORIZATION, "Bearer good")
                .exchange()
                .expectStatus().is5xxServerError();
    }

    @Test
    void allowsAuthRouteWithoutToken() {
        client().post().uri("/api/v1/auth/login")
                .exchange()
                .expectStatus().is5xxServerError();
    }

    private WebTestClient client() {
        return WebTestClient.bindToApplicationContext(context)
                .apply(springSecurity())
                .configureClient()
                .build();
    }

    private Jwt jwt(String role) {
        Instant now = Instant.now();
        return Jwt.withTokenValue("token")
                .header("alg", "RS256")
                .issuer("auth-service")
                .subject("user-1")
                .issuedAt(now)
                .expiresAt(now.plusSeconds(900))
                .claim("username", "staff")
                .claim("roles", List.of(role))
                .build();
    }
}
