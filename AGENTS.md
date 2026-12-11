# AGENTS.md

## Repo shape
- Maven reactor (`pom.xml`): `grpc-contracts`, `billing-service`, `patient-service`, `analytics-service`, `api-gateway`, `auth-service` (scaffold only: no Dockerfile/compose wiring).
- Spring Boot 4.1.2 / Java 21. `patient-service`: REST + JPA/Flyway + gRPC client + Kafka producer. `billing-service`: gRPC server + JPA/Flyway. `analytics-service`: Kafka consumer. `api-gateway`: Spring Cloud Gateway (WebFlux) + Redis request rate limiting.
- Shared proto/contracts: `grpc-contracts/src/main/proto` (billing RPC, `patient.created.v1` event). Dependents use `com.patientmanagement:grpc-contracts:0.0.1-SNAPSHOT`.

## Commands (repo root)
- Build all: `./mvnw clean install`
- Build one module + deps (required after proto/contract changes): `./mvnw -pl <module> -am clean package`
- Run one service: `./mvnw -pl <module> spring-boot:run` (needs deps/env from config/compose)
- Tests: `./mvnw test` or `./mvnw -pl <module> test`
- Single test class/method: `./mvnw -pl patient-service test -Dtest=PatientServiceTest` / `-Dtest=PatientServiceTest#methodName`
- Local stack: `docker compose up --build` (`compose.yaml`, source of truth for ports/wiring). Dockerfiles build with `./mvnw -q -DskipTests -pl <service> -am package` from repo root context.

## Runtime/config facts
- Ports/wiring (`compose.yaml`): gateway `8080`, patient `8081`, billing gRPC `9090`, Postgres `5400/5401`, Kafka `9092` (`kafka:29092` internal), Redis `6379`.
- Gateway (`api-gateway/src/main/resources/application.yaml`): `/api/v1/patients/**` -> `PATIENT_SERVICE_URI` (Redis rate limit, key resolver bean) and `/v3/api-docs/**` -> patient-service.
- `patient-service` calls billing gRPC channel `spring.grpc.client.channel.billing.target` (`BILLING_SERVICE_HOST/PORT`) and publishes `PatientCreatedEvent` to `app.kafka.topics.patient-created=patient.created.v1` via `@TransactionalEventListener(AFTER_COMMIT)` (`PatientEventPublisher`).
- `analytics-service` consumes same topic (`group-id: analytics-service`, byte[] protobuf payload).
- DB services use Flyway (`db/migration`) and JPA `ddl-auto: validate`; dev configs expect `DB_HOST/PORT/NAME/USERNAME/PASSWORD` env vars.
- `patient-service` tests use `application-test.yaml` (H2 in-memory, Kafka admin/health disabled). Existing tests: unit (`*Test`) + Spring context/integration tests (`*ApplicationTests`, `*IntegrationTest`).

## Conventions/gotchas
- Keep API DTOs/validation in `dto/`, MapStruct mapping in `mapper/`, persistence in `entity/repository`; controllers thin, business logic in `service`.
- Proto changes require updating `grpc-contracts` and rebuilding dependents with `-am`.
- Manual HTTP examples: `api-requests/patient-service/*.http`.
- No README/CI/lint/format config found; do not invent extra build steps. `volumes/` is local DB data (gitignored/dockerignored).
