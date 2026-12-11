# SPEC 01 — Servicio de autenticación (JWT + refresh tokens)

> **Status:** Implemented
> **Depends on:** Ninguna (primera spec)
> **Date:** 2026-12-10
> **Objective:** Construir `auth-service` con emisión, rotación y revocación de JWT de acceso y refresh tokens, gestión
> de usuarios ADMIN/STAFF y validación de JWT en el `api-gateway`.

## Por qué existe esta spec

El proyecto necesita proteger sus APIs y hoy el `api-gateway` no tiene seguridad. Se descarta montar un Authorization
Server OAuth2/OIDC completo (demasiada configuración para una API propia) y se adopta un enfoque estándar pero simple:
JWT **RS256** de acceso corto + refresh opacos rotativos. El `auth-service` publica un **JWKS**, de modo que el
`gateway` valida tokens con la clave pública sin compartir el secreto privado. Esto deja la puerta abierta a OAuth2/OIDC
en el futuro sin pagar su complejidad hoy.

## Scope

**In:**

- `auth-service` con capas `controller/service/repository/entity/dto/mapper/security/exception/config`, estilo de
  `patient-service`/`billing-service`.
- Persistencia con PostgreSQL (`auth_db`) vía Flyway (`V1`, `V2`), JPA con `ddl-auto: validate`.
- Entidades `users` y `refresh_tokens`.
- JWT de acceso RS256 (TTL 15 min) firmado por `auth-service`, con claims `sub`, `username`, `roles`, `iss`, `iat`,
  `exp`, `jti`.
- Refresh tokens opacos, guardados como hash SHA-256, rotación con **detección de reuso** por familia y TTL 30 días;
  revocación en DB.
- Endpoints REST bajo `/api/v1/auth`: `POST /login`, `POST /refresh`, `POST /logout`, `GET /.well-known/jwks.json`,
  `GET /me`, `POST /users` (solo ADMIN).
- Rol único por usuario (`ADMIN`, `STAFF`); bootstrap del primer admin desde variables de entorno; alta de más usuarios
  vía endpoint ADMIN.
- Contraseñas con BCrypt.
- Claves RSA y secretos por variables de entorno (nunca en el repo).
- Integración con `api-gateway`: ruta `/api/v1/auth/**` (pública) y validación JWT + roles (`ADMIN`/`STAFF`) en
  `/api/v1/patients/**`.
- Rate limiting Redis en `/login` y `/refresh` reusando el mecanismo existente del gateway.
- `Dockerfile` de `auth-service`, `auth-service-db` y servicio `auth-service` en `compose.yaml`.

**Out of scope (para specs futuras):**

- Registro público (`/register`) y rol `PATIENT` con acceso a su propio perfil (requiere enlazar identidad con
  `patient-service`).
- Authorization Server OAuth2/OIDC completo, login social, consent, discovery.
- MFA, bloqueo por intentos fallidos, recuperación/verificación de contraseña por email.
- Denylist de access tokens (solo se acota con TTL corto).
- Rotación automática de claves de firma (se soporta `kid` para hacerlo después).
- OpenAPI/Swagger para `auth-service`.
- Cambios en la seguridad de `patient-service` (confía en la red interna).

## Data model

Tablas PostgreSQL en `auth_db`.

```sql
-- V1__create_users_table.sql
CREATE TABLE users
(
    id            VARCHAR(36)                 NOT NULL,
    username      VARCHAR(100)                NOT NULL,
    password_hash VARCHAR(100)                NOT NULL,
    role          VARCHAR(20)                 NOT NULL,
    enabled       BOOLEAN                     NOT NULL DEFAULT TRUE,
    created_at    TIMESTAMP(6) WITH TIME ZONE NOT NULL,
    updated_at    TIMESTAMP(6) WITH TIME ZONE NOT NULL,
    CONSTRAINT pk_users PRIMARY KEY (id),
    CONSTRAINT uk_users_username UNIQUE (username)
);

-- V2__create_refresh_tokens_table.sql
CREATE TABLE refresh_tokens
(
    id                   VARCHAR(36)                 NOT NULL,
    token_hash           VARCHAR(64)                 NOT NULL,
    user_id              VARCHAR(36)                 NOT NULL,
    family_id            VARCHAR(36)                 NOT NULL,
    expires_at           TIMESTAMP(6) WITH TIME ZONE NOT NULL,
    revoked              BOOLEAN                     NOT NULL DEFAULT FALSE,
    replaced_by_token_id VARCHAR(36),
    created_at           TIMESTAMP(6) WITH TIME ZONE NOT NULL,
    CONSTRAINT pk_refresh_tokens PRIMARY KEY (id),
    CONSTRAINT uk_refresh_tokens_hash UNIQUE (token_hash),
    CONSTRAINT fk_refresh_tokens_user FOREIGN KEY (user_id) REFERENCES users (id)
);
CREATE INDEX ix_refresh_tokens_family ON refresh_tokens (family_id);
CREATE INDEX ix_refresh_tokens_user ON refresh_tokens (user_id);
```

Convenciones (coherentes con `patient-service`):

- IDs `VARCHAR(36)` UUID generados por la app; `created_at/updated_at` con `@CreationTimestamp`/`@UpdateTimestamp`.
- `role` persistido como texto y mapeado al enum `Role { ADMIN, STAFF }` (`@Enumerated(EnumType.STRING)`).
- `token_hash` = SHA-256 hex (64 chars) del refresh opaco; el valor crudo nunca se guarda.
- `family_id` agrupa todos los refresh de una sesión para invalidar la familia ante reuso.

DTOs (`dto/`): `LoginRequest(username, password)`, `RefreshRequest(refreshToken)`, `LogoutRequest(refreshToken)`,
`TokenResponse(accessToken, tokenType="Bearer", expiresIn, refreshToken)`,
`UserCreateRequest(username, password, role)`, `UserResponse(id, username, role, enabled, createdAt)`,
`MeResponse(id, username, role)`.

## Implementation plan

1. Añadir dependencias a `auth-service/pom.xml`: `spring-boot-starter-data-jpa`, `spring-boot-starter-validation`,
   `spring-boot-starter-flyway`, `flyway-database-postgresql`, driver `postgresql`, `spring-security-crypto` (BCrypt),
   `spring-security-oauth2-jose` (Nimbus RS256/JWKS), `h2` (runtime), `mapstruct`, y los starters `*-test`. Resultado:
   el módulo compila.
2. Crear `V1__create_users_table.sql` y `V2__create_refresh_tokens_table.sql`; añadir `application.yaml`,
   `application-dev.yaml`, `application-test.yaml` (datasource dev por env, H2 en test,
   `jpa.hibernate.ddl-auto: validate`, `server.port: 8082`, properties `app.jwt.*`). Resultado: arranca contra `auth_db`
   y valida el esquema.
3. Implementar `entity/UserEntity`, `entity/Role`, `repository/UserRepository`, `mapper/UserMapper`,
   `service/UserService` (crear/buscar) y `config/AdminBootstrap` (`ApplicationRunner` idempotente). Resultado: se
   bootstrapea el admin y se pueden crear usuarios.
4. Implementar `entity/RefreshTokenEntity`, `repository/RefreshTokenRepository`, `service/RefreshTokenService` (generar
   opaco + hash, crear, rotar con detección de reuso por familia, revocar). Añadir `RefreshTokenServiceTest` (unitario).
   Resultado: ciclo de vida de refresh cubierto por test.
5. Implementar `config/JwtProperties`, `config/JwtKeyConfig` (par RSA desde env, `JwtEncoder`/`JwtDecoder`, JWK),
   `security/JwtService` (emitir RS256, decodificar) y `controller/JwksController` (`/.well-known/jwks.json`).
   Resultado: se emiten/verifican tokens y se sirve JWKS.
6. Implementar DTOs, `service/AuthService` (login, refresh, logout, me), `controller/AuthController`,
   `controller/UserController` y `exception/GlobalExceptionHandler` con `ProblemDetail`. Añadir `AuthControllerTest`
   (MockMvc). Resultado: API de auth completa localmente.
7. Crear `auth-service/Dockerfile` y `.dockerignore` (como `patient-service`); añadir `auth-service-db` y `auth-service`
   a `compose.yaml` con env (`DB_*`, `JWT_PRIVATE_KEY`, `JWT_PUBLIC_KEY`, `BOOTSTRAP_ADMIN_*`). Resultado:
   `docker compose up auth-service` funciona.
8. En `api-gateway`: añadir `spring-boot-starter-oauth2-resource-server`; crear `config/SecurityConfig`
   (`SecurityWebFilterChain`: públicas las rutas de auth, `hasAnyRole('ADMIN','STAFF')` en `/api/v1/patients/**`,
   decoder por JWKS con validación de issuer, converter de claim `roles`→`ROLE_*`); añadir ruta `/api/v1/auth/**` y rate
   limit; env `AUTH_SERVICE_URI`/`AUTH_JWKS_URI` y wiring en compose. Añadir test de seguridad del gateway. Resultado:
   flujo end-to-end por el gateway.

## Acceptance criteria

- [x] `./mvnw -pl auth-service -am clean package` pasa y `./mvnw -pl api-gateway -am clean package` pasa.
- [x] Con perfil `dev`, la app arranca contra `auth_db`, Flyway aplica `V1`/`V2` y `ddl-auto: validate` no falla.
- [x] Con `BOOTSTRAP_ADMIN_*` definido, el admin se crea en el primer arranque y **no** se duplica al reiniciar.
- [x] `POST /api/v1/auth/users` con token ADMIN → 201; con token STAFF → 403; sin token → 401.
- [x] `POST /api/v1/auth/login` con credenciales válidas → 200 con `accessToken`, `refreshToken`, `expiresIn`; con
  credenciales inválidas → 401.
- [x] El access token es RS256, `exp - iat ≈ 900s` e incluye `sub`, `username`, `roles`, `iss`, `jti`.
- [x] `GET /api/v1/auth/.well-known/jwks.json` devuelve un JWK cuyo `kid` coincide con el del token y la firma valida
  contra él.
- [x] `POST /refresh` con token válido → nuevo par; el refresh anterior queda rechazado; reusar uno ya rotado revoca
  toda la familia (tokens posteriores → 401).
- [x] `POST /logout` revoca el refresh indicado; usarlo después → 401.
- [x] `GET /me` con access token válido devuelve `id`, `username`, `role`; sin token o token inválido → 401.
- [x] Contraseñas persistidas como hash BCrypt; refresh persistidos como hash SHA-256 (nunca en claro).
- [x] Secretos (claves RSA, credenciales DB, admin bootstrap) provienen de variables de entorno; no hay secretos en el
  repo.
- [x] A través del gateway: `/api/v1/patients/**` sin token → 401; con token STAFF/ADMIN → se reenvía a
  `patient-service`; token inválido/expirado → 401.
- [x] A través del gateway: `/api/v1/auth/login` funciona sin token y está sujeto a rate limiting Redis.
- [x] `docker compose up --build` levanta `auth-service` y `auth-service-db` saludables y el gateway enruta a
  `auth-service`.

## Decisions

- **Sí:** JWT propio RS256 + refresh opaco rotativo. **No:** Authorization Server OAuth2/OIDC completo
  (config/complejidad desproporcionada para una API propia); se expone JWKS para mantener compatibilidad estándar.
- **Sí:** RS256 asimétrico para que el gateway valide con la clave pública. **No:** HS256 (acoplaría el secreto entre
  servicios).
- **Sí:** usuarios internos `ADMIN`/`STAFF`. **No:** auto-registro ni rol `PATIENT` (exigiría enlazar identidad con
  `patient-service`; spec futura).
- **Sí:** alta solo por admin/seed; primer admin por env, resto por endpoint ADMIN. **No:** `/register` público.
- **Sí:** un rol por usuario (enum) por simplicidad. **No:** roles/permisos muchos-a-muchos.
- **Sí:** validación JWT solo en el gateway para rutas protegidas; `auth-service` decodifica su propio token únicamente
  para `/me` (es dueño de las claves). **No:** validar también en `patient-service` (defensa en profundidad innecesaria
  ahora).
- **Sí:** refresh opaco hasheado con detección de reuso por familia, TTL 30 días; access 15 min. **No:** refresh de
  larga vida sin rotación.
- **Sí:** claves RSA desde env en PEM. **No:** generarlas al arranque o persistirlas en DB (añade complejidad y riesgo
  de invalidar tokens).
- **Sí:** reutilizar el rate limiter Redis del gateway en `/login` y `/refresh`. **No:** MFA ni bloqueo de cuenta por
  ahora.
- **Sí:** `username` como identificador de login. **No:** flujos de email/verificación.
- **Asumido por defecto:** puerto `8082` para `auth-service`, `auth-service-db` en `5402`, access TTL `15m`, refresh TTL
  `30d`, skew de reloj 60s.

## Risks

| Risk                                                                  | Mitigation                                                                            |
|-----------------------------------------------------------------------|---------------------------------------------------------------------------------------|
| Fuga de la clave privada vía env                                      | Usar `.env` (gitignored); solo la clave pública se publica en JWKS.                   |
| `patient-service` publica el puerto 8081 y podría saltarse el gateway | Aceptable en dev; en prod dejar el puerto interno o añadir validación en el servicio. |
| Access tokens revocados siguen válidos hasta expirar (≤15 min)        | TTL corto acota la ventana; revocar refresh impide renovar.                           |
| Desfase de reloj auth-service ↔ gateway                               | Usar skew por defecto de Nimbus (60s) y documentarlo.                                 |
| Redis caído afecta al rate limiter                                    | Definir comportamiento del gateway (fail-open) y registrarlo.                         |
| No hay rotación de claves                                             | Incluir `kid` y JWKS multi-clave para permitir rotación futura.                       |

## What is **not** in this spec

- Auto-registro y rol `PATIENT`.
- OAuth2/OIDC completo, login social, consent.
- MFA, bloqueo de cuenta, recuperación de contraseña por email.
- Denylist de access tokens.
- Rotación automática de claves de firma.
- OpenAPI/Swagger de `auth-service`.
- Cambios en la capa de seguridad de `patient-service`.
