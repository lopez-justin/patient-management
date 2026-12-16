# Patient Management

Microservice patient-management system built with Spring Boot 4.1.2 and Java 21.

| Module | Role | Port |
|--------|------|------|
| `api-gateway` | Spring Cloud Gateway (WebFlux), JWT validation, Redis rate limiting | `8080` |
| `auth-service` | Login, refresh rotation/reuse detection, user management, JWKS (RS256) | `8082` |
| `patient-service` | Patient REST API, JPA/Flyway, billing gRPC client, Kafka producer | `8081` |
| `billing-service` | Billing gRPC server, JPA/Flyway | `9090` |
| `analytics-service` | Kafka consumer for `patient.created.v1` | — |
| `grpc-contracts` | Shared protobuf contracts and events | — |
| `infra` | AWS CDK stack for LocalStack | — |

Datastores in the local stack: PostgreSQL (`5400` patient, `5401` billing, `5402` auth),
Kafka (`9092`), Redis (`6379`). All external API traffic goes through the gateway on
`http://localhost:8080`.

## Prerequisites

- Java 21 (the Maven wrapper `./mvnw` is included, no Maven install needed)
- Docker Engine with Docker Compose v2
- OpenSSL (to generate the JWT key pair)
- LocalStack Pro auth token (LocalStack path only)

## Configuration

All configuration lives in a single `.env` file at the repository root. It is
gitignored and must never be committed.

```bash
cp .env.example .env
```

Edit `.env` and fill in the required values:

- `PATIENT_DB_PASSWORD`, `BILLING_DB_PASSWORD`, `AUTH_DB_PASSWORD` — database
  passwords. The example defaults work for local development; change them for
  any shared environment.
- `BOOTSTRAP_ADMIN_USERNAME`, `BOOTSTRAP_ADMIN_PASSWORD` — initial admin user
  created by `auth-service` on startup.
- `JWT_PRIVATE_KEY`, `JWT_PUBLIC_KEY` — RS256 key pair in PEM format (see below).
- `LOCALSTACK_AUTH_TOKEN`, `GRAFANA_ADMIN_PASSWORD` — only needed for the
  LocalStack path.

Hosts, ports, and URIs (`DB_HOST`, `DB_PORT`, `DB_NAME`, `DB_USERNAME`,
`BILLING_SERVICE_*`, `KAFKA_BOOTSTRAP_SERVERS`, `REDIS_*`, `*_SERVICE_URI`,
`AUTH_JWKS_URI`, `SPRING_PROFILES_ACTIVE`, `JWT_ISSUER`, `JWT_KEY_ID`,
`JWT_CLOCK_SKEW`) are not part of `.env`; `compose.yaml` and the CDK set them.

`compose.yaml` uses `${VAR:?...}` for every secret and fails fast with the
missing variable name if a value is absent.

### Generating JWT keys

Generate a 2048-bit RSA key pair in PEM format:

```bash
openssl genpkey -algorithm RSA -pkeyopt rsa_keygen_bits:2048 -out private.pem
openssl pkey -in private.pem -pubout -out public.pem
```

Both `.pem` files are gitignored. Embed them in `.env` as multiline values
inside double quotes:

```text
JWT_PRIVATE_KEY="-----BEGIN PRIVATE KEY-----
...base64 body...
-----END PRIVATE KEY-----"
JWT_PUBLIC_KEY="-----BEGIN PUBLIC KEY-----
...base64 body...
-----END PUBLIC KEY-----"
```

The private key is a PKCS#8 `PRIVATE KEY` block and the public key is a
`PUBLIC KEY` block. Keep the opening and closing quotes on the first and last
line respectively. Do not use `\n` escapes or base64 encoding.

Validate the file is readable by Compose (this prints the secrets to your
terminal, so do not share the output):

```bash
docker compose config >/dev/null && echo OK
```

## Quickstart with Docker Compose

1. Copy the environment contract and fill in the required values (see
   [Configuration](#configuration)).
2. Build and start the whole stack:

   ```bash
   docker compose up --build -d
   ```

3. Wait until the services are healthy:

   ```bash
   docker compose ps
   ```

4. Log in as the bootstrap admin and call the API through the gateway:

   ```bash
   curl -s -X POST http://localhost:8080/api/v1/auth/login \
     -H 'Content-Type: application/json' \
     -d '{"username":"admin","password":"<BOOTSTRAP_ADMIN_PASSWORD>"}'
   ```

   The response contains `accessToken` and `refreshToken`.

PostgreSQL data is stored under `./volumes/<service>-db`. To reset local data,
stop the stack with `docker compose down` and remove the relevant directory.

### Running a service locally with Maven

Each service's `application.yaml` contains development defaults for
`localhost` and the Compose database ports (`5400` patient, `5401` billing,
`5402` auth), so a single service can run without exporting `DB_*`:

```bash
docker compose up -d patient-service-db
./mvnw -pl patient-service spring-boot:run
```

Other services can be started the same way with their own database service
(`billing-service-db`, `auth-service-db`). `auth-service` additionally needs
`JWT_PRIVATE_KEY`, `JWT_PUBLIC_KEY`, and `BOOTSTRAP_ADMIN_PASSWORD` in the
environment.

## LocalStack (CDK path)

The `infra/` module defines the same topology as a CDK stack (`VPC`, `RDS`,
`MSK`, `ElastiCache`, `ECS Fargate`, `ALB`) and deploys it against LocalStack
Pro.

1. Fill in the LocalStack variables in `.env` (`LOCALSTACK_AUTH_TOKEN` is
   mandatory).
2. Start LocalStack. Compose uses the directory of `infra/compose.yaml` as the
   project directory, so pass the root `.env` explicitly:

   ```bash
   docker compose --env-file .env -f infra/compose.yaml up -d
   ```

3. Build and push the application images to the LocalStack ECR:

   ```bash
   ./infra/scripts/build-images.sh
   ```

4. Synthesize the CDK template and deploy the stack:

   ```bash
   ./infra/scripts/deploy.sh
   ```

   The script prints `ALB DNS: ...` when the stack completes. Both scripts load
   `$ROOT_DIR/.env` and exit with an error telling you to run
   `cp .env.example .env` if it is missing.

The stack is expected at `http://localhost:4566` (LocalStack gateway). CDK
synth alone can be run with `./mvnw -f infra/pom.xml compile exec:java` after
loading `.env` into the shell; it fails naming any missing required variable.

## Environment variable catalog

### `.env` variables

| Variable | Required | Example / default | Used by |
|----------|----------|-------------------|---------|
| `LOCALSTACK_AUTH_TOKEN` | LocalStack | `<your token>` | LocalStack container |
| `AWS_ENDPOINT_URL` | LocalStack | `http://localhost:4566` | `infra` scripts |
| `AWS_DEFAULT_REGION` | LocalStack | `us-east-1` | `infra` scripts, CDK |
| `AWS_ACCESS_KEY_ID` | LocalStack | `test` | `infra` scripts |
| `AWS_SECRET_ACCESS_KEY` | LocalStack | `test` | `infra` scripts |
| `ECR_REGISTRY` | LocalStack | `000000000000.dkr.ecr.us-east-1.localhost.localstack.cloud:4566` | image build/push, CDK |
| `ECR_TAG` | LocalStack | `latest` | image build/push, CDK |
| `CFN_BUCKET` | LocalStack | `patient-management-cfn` | `deploy.sh` |
| `STACK_NAME` | LocalStack | `patient-management-local` | `deploy.sh` |
| `PATIENT_DB_PASSWORD` | Compose, LocalStack | `patient_password` | patient DB and service |
| `BILLING_DB_PASSWORD` | Compose, LocalStack | `billing_password` | billing DB and service |
| `AUTH_DB_PASSWORD` | Compose, LocalStack | `auth_password` | auth DB and service |
| `BOOTSTRAP_ADMIN_USERNAME` | No | `admin` | `auth-service` |
| `BOOTSTRAP_ADMIN_PASSWORD` | Compose, LocalStack | `<set a password>` | `auth-service` |
| `JWT_PRIVATE_KEY` | Compose, LocalStack | PEM block in double quotes | `auth-service` |
| `JWT_PUBLIC_KEY` | Compose, LocalStack | PEM block in double quotes | `auth-service` |
| `GRAFANA_ADMIN_USER` | No | `admin` | Grafana (LocalStack) |
| `GRAFANA_ADMIN_PASSWORD` | LocalStack | `<set a password>` | Grafana (LocalStack) |

### Variables set by Compose and CDK

These are topology values, not secrets, and must not be added to `.env`:
`DB_HOST`, `DB_PORT`, `DB_NAME`, `DB_USERNAME`, `BILLING_SERVICE_HOST`,
`BILLING_SERVICE_PORT`, `KAFKA_BOOTSTRAP_SERVERS`, `REDIS_HOST`, `REDIS_PORT`,
`PATIENT_SERVICE_URI`, `AUTH_SERVICE_URI`, `AUTH_JWKS_URI`,
`SPRING_PROFILES_ACTIVE`, `JWT_ISSUER`, `JWT_KEY_ID`, `JWT_CLOCK_SKEW`.

## API examples

All examples go through the gateway at `http://localhost:8080`. The `.http`
files under `api-requests/` mirror these requests for IntelliJ HTTP Client.

Log in and capture the access token:

```bash
TOKEN=$(curl -s -X POST http://localhost:8080/api/v1/auth/login \
  -H 'Content-Type: application/json' \
  -d '{"username":"admin","password":"<BOOTSTRAP_ADMIN_PASSWORD>"}' \
  | sed -E 's/.*"accessToken":"([^"]+)".*/\1/')
```

Create a `STAFF` user (ADMIN only):

```bash
curl -s -X POST http://localhost:8080/api/v1/auth/users \
  -H 'Content-Type: application/json' \
  -H "Authorization: Bearer $TOKEN" \
  -d '{"username":"staff1","password":"password123","role":"STAFF"}'
```

Inspect the current user:

```bash
curl -s http://localhost:8080/api/v1/auth/me \
  -H "Authorization: Bearer $TOKEN"
```

Create a patient:

```bash
curl -s -X POST http://localhost:8080/api/v1/patients \
  -H 'Content-Type: application/json' \
  -H "Authorization: Bearer $TOKEN" \
  -d '{
    "name": "Test 2",
    "email": "test2@example.com",
    "address": "1231 Main St",
    "birthDate": "2000-02-20",
    "phoneNumber": "0000000001"
  }'
```

List patients:

```bash
curl -s "http://localhost:8080/api/v1/patients?page=0&size=20&sort=name,asc" \
  -H "Authorization: Bearer $TOKEN"
```

Get, update, or delete a patient by ID:

```bash
curl -s http://localhost:8080/api/v1/patients/<patientId> \
  -H "Authorization: Bearer $TOKEN"

curl -s -X PUT http://localhost:8080/api/v1/patients/<patientId> \
  -H 'Content-Type: application/json' \
  -H "Authorization: Bearer $TOKEN" \
  -d '{
    "name": "Test 2 Updated",
    "email": "test2@example.com",
    "address": "1231 Main St",
    "birthDate": "2000-02-20",
    "phoneNumber": "0000000002"
  }'

curl -s -X DELETE http://localhost:8080/api/v1/patients/<patientId> \
  -H "Authorization: Bearer $TOKEN"
```

Public endpoints: `GET /api/v1/auth/.well-known/jwks.json` and
`POST /api/v1/auth/{login,refresh,logout}`. Patient endpoints require a valid
access token with the `ADMIN` or `STAFF` role; without one the gateway returns
`401`.

## Tests

Run all module tests:

```bash
./mvnw test
```

Run one module:

```bash
./mvnw -pl patient-service test
```

Run a single test class or method:

```bash
./mvnw -pl patient-service test -Dtest=PatientServiceTest
./mvnw -pl patient-service test -Dtest=PatientServiceTest#methodName
```

Tests use an in-memory H2 database and the `test` profile
(`application-test.yaml`); no Docker containers are required.

## Troubleshooting

- **`required variable X is missing a value` from `docker compose`**: create
  `.env` from `.env.example` and fill in the variable. Run Compose from the
  repository root so it picks up the root `.env`, or pass `--env-file .env`.
- **`ERROR: falta .../.env. Ejecuta: cp .env.example .env` from the infra
  scripts**: copy the example to the repository root and edit it.
- **JWT key errors at startup**: verify the PEM blocks are multiline inside
  double quotes with no literal `\n`, and that `docker compose config` exits 0.
  If your shell environment already exports valid keys, you can bypass the
  `.env` value with `export JWT_PRIVATE_KEY="$(cat private.pem)"` before
  starting Compose.
- **LocalStack does not respond on `http://localhost:4566`**: confirm
  `docker compose --env-file .env -f infra/compose.yaml up -d` is running and
  that `LOCALSTACK_AUTH_TOKEN` is a valid LocalStack Pro token.
- **`docker compose -f infra/compose.yaml` does not see the root `.env`**:
  Compose resolves `.env` relative to the compose file directory; always add
  `--env-file .env`.
- **Port already in use**: the stack binds `5400-5402`, `6379`, `8080-8082`,
  `9090`, and `9092`. Stop conflicting local services or containers.
- **`401` on patient endpoints**: log in again and pass a fresh access token;
  access tokens expire after 15 minutes.
- **CDK synth fails naming a missing variable**: load `.env` before running it,
  either through `./infra/scripts/deploy.sh` or by sourcing `.env` into the
  shell.
