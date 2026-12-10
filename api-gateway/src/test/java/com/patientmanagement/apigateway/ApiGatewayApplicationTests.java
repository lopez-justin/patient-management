package com.patientmanagement.apigateway;

import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;

@SpringBootTest(properties = {
        "app.jwt.jwks-uri=http://localhost:9999/.well-known/jwks.json",
        "app.jwt.issuer=auth-service",
        "spring.data.redis.host=localhost",
        "spring.data.redis.port=6379"
})
class ApiGatewayApplicationTests {

    @Test
    void contextLoads() {
    }

}
