# SPEC 03 — Configuración reproducible: `.env` raíz y README

> **Status:** Implemented
> **Depends on:** SPEC 01, SPEC 02
> **Date:** 2026-12-16
> **Objective:** Centralizar la configuración en un `.env` raíz y documentar en un README en inglés cómo ejecutar el proyecto con Docker Compose y con LocalStack.

## Por qué existe esta spec

Hoy la configuración está dispersa: `compose.yaml` lleva credenciales literales, `infra/.env` solo sirve a los scripts de LocalStack, y cada `application-dev.yaml` resuelve las variables de base de datos de forma distinta. Alguien que clona el repo no sabe qué variables definir ni en qué orden arrancar. Esta spec deja un único contrato de variables en la raíz, hace que compose y el CDK lo consuman, y añade un README que reproduce ambos caminos.

## Scope

**In:**

- `.env.example` en la raíz con todas las variables de secretos y de LocalStack, agrupadas y comentadas.
- `.env` real en la raíz, gitignored (ya cubierto por `.gitignore`).
- `compose.yaml` parametrizado: contraseñas de las 3 bases y secretos de `auth-service` salen del `.env`; sin literales de contraseña.
- `application.yaml` de `patient-service`, `billing-service` y `auth-service` como fuente única del datasource con placeholders `${DB_*:<default>}`; `application-dev.yaml` queda solo con logging y `format_sql`.
- CDK: `PatientManagementStack` exige por entorno las contraseñas de RDS, claves JWT, contraseña de bootstrap admin y contraseña de Grafana; sin fallbacks literales para secretos.
- `infra/scripts/deploy.sh` y `infra/scripts/build-images.sh` cargan `.env` de la raíz y fallan con mensaje claro si falta; `deploy.sh` invoca `"$ROOT_DIR/mvnw"`.
- Eliminar `infra/.env` e `infra/.env.example`.
- `README.md` en inglés en la raíz: prerequisitos, quickstart con Compose, camino LocalStack, catálogo de variables, generación de claves JWT, endpoints con ejemplos curl, tests y troubleshooting.
- Documentar el arranque de LocalStack con `docker compose --env-file .env -f infra/compose.yaml up -d`.

**Out of scope (para specs futuras):**

- Despliegue en una cuenta AWS real; solo se documenta LocalStack.
- Perfil `prod` o `application-prod.yaml`.
- Secrets Manager, SSM o cualquier gestor de secretos externo.
- Cambiar la topología de `compose.yaml` o del CDK (servicios, puertos, recursos).
- CI/CD, multi-entorno o automatización del README.
- READMEs por módulo.
- Codificar claves en base64 o introducir un script de generación de claves.
- Cambios en la API, en la seguridad o en el comportamiento de los servicios.

## Data model

Esta spec no introduce datos de aplicación ni cambia el esquema. Define el contrato de variables.

`.env.example` (raíz, versionado; `.env` real gitignored):

```text
# LocalStack (infra/)
LOCALSTACK_AUTH_TOKEN=<obligatoria>
AWS_ENDPOINT_URL=http://localhost:4566
AWS_DEFAULT_REGION=us-east-1
AWS_ACCESS_KEY_ID=test
AWS_SECRET_ACCESS_KEY=test
ECR_REGISTRY=000000000000.dkr.ecr.us-east-1.localhost.localstack.cloud:4566
ECR_TAG=latest
CFN_BUCKET=patient-management-cfn
STACK_NAME=patient-management-local

# PostgreSQL (Docker Compose, dev)
PATIENT_DB_PASSWORD=patient_password
BILLING_DB_PASSWORD=billing_password
AUTH_DB_PASSWORD=auth_password

# auth-service
BOOTSTRAP_ADMIN_USERNAME=admin
BOOTSTRAP_ADMIN_PASSWORD=<obligatoria>
JWT_PRIVATE_KEY="<PEM privado, multilínea entre comillas dobles>"
JWT_PUBLIC_KEY="<PEM público, multilínea entre comillas dobles>"

# Grafana (LocalStack)
GRAFANA_ADMIN_USER=admin
GRAFANA_ADMIN_PASSWORD=<obligatoria>
```

Variables que **no** viven en `.env` porque las fijan `compose.yaml` o el CDK: `DB_HOST`, `DB_PORT`, `DB_NAME`, `DB_USERNAME`, `BILLING_SERVICE_HOST`, `BILLING_SERVICE_PORT`, `KAFKA_BOOTSTRAP_SERVERS`, `REDIS_HOST`, `REDIS_PORT`, `PATIENT_SERVICE_URI`, `AUTH_SERVICE_URI`, `AUTH_JWKS_URI`, `SPRING_PROFILES_ACTIVE`, `JWT_ISSUER`, `JWT_KEY_ID`, `JWT_CLOCK_SKEW`.

Contrato de compose (ejemplos de las tres bases):

```yaml
# DB del servicio
POSTGRES_PASSWORD: ${PATIENT_DB_PASSWORD:?PATIENT_DB_PASSWORD is required}
# Servicio de aplicación
DB_PASSWORD: ${PATIENT_DB_PASSWORD:?PATIENT_DB_PASSWORD is required}
```

```yaml
# auth-service
JWT_PRIVATE_KEY: ${JWT_PRIVATE_KEY:?JWT_PRIVATE_KEY is required}
JWT_PUBLIC_KEY: ${JWT_PUBLIC_KEY:?JWT_PUBLIC_KEY is required}
BOOTSTRAP_ADMIN_PASSWORD: ${BOOTSTRAP_ADMIN_PASSWORD:?BOOTSTRAP_ADMIN_PASSWORD is required}
```

Defaults de desarrollo en `application.yaml` para ejecución directa con Maven:

```yaml
# patient-service
DB_HOST: localhost, DB_PORT: 5400, DB_NAME: patient_db,
DB_USERNAME: patient_user, DB_PASSWORD: patient_password

# billing-service
DB_HOST: localhost, DB_PORT: 5401, DB_NAME: billing_db,
DB_USERNAME: billing_user, DB_PASSWORD: billing_password

# auth-service
DB_HOST: localhost, DB_PORT: 5402, DB_NAME: auth_db,
DB_USERNAME: auth_user, DB_PASSWORD: auth_password
```

## Implementation plan

1. Crear `.env.example` en la raíz con el contrato anterior y verificar que `.env` sigue ignorado (`git check-ignore .env`). Resultado: existe el contrato; copiarlo es el único paso previo.
2. Parametrizar `compose.yaml`: reemplazar las contraseñas literales de `patient-service-db`/`patient-service`, `billing-service-db`/`billing-service` y `auth-service-db`/`auth-service` por `${*_DB_PASSWORD:?...}`; mantener los secretos de `auth-service` como obligatorios. Resultado: `docker compose config` resuelve todo desde `.env` y falla con mensaje claro si falta una variable.
3. Consolidar `application.yaml`/`application-dev.yaml` en `patient-service`, `billing-service` y `auth-service`: mover datasource, driver y `ddl-auto: validate` a `application.yaml` con defaults `localhost:5400/5401/5402`; dejar en `application-dev.yaml` solo logging y `format_sql`. Resultado: `./mvnw test` sigue pasando y `spring-boot:run` arranca con los defaults.
4. En `infra/`: añadir `requireEnv(...)` en `PatientManagementStack` para contraseñas de RDS, claves JWT, bootstrap admin y Grafana; cambiar ambos scripts para cargar `$ROOT_DIR/.env` y fallar si no existe; usar `"$ROOT_DIR/mvnw"` en `deploy.sh`; borrar `infra/.env` e `infra/.env.example`. Resultado: el synth exige `.env` y el despliegue en LocalStack usa el contrato raíz.
5. Escribir `README.md` en inglés con: overview y puertos, prerequisitos, configuración y generación de claves JWT, quickstart con Compose, camino LocalStack (`--env-file .env`), catálogo de variables, ejemplos curl de login/pacientes, tests y troubleshooting. Resultado: un clone limpio se reproduce siguiendo solo el README.

## Acceptance criteria

- [x] `.env.example` existe en la raíz, está versionado y no contiene secretos reales; `git check-ignore .env` confirma que `.env` está ignorado.
- [x] `cp .env.example .env` con PEM válidos hace que `docker compose config` termine con código 0 y muestre las contraseñas y claves provenientes de `.env`.
- [x] Cambiar `PATIENT_DB_PASSWORD` en `.env` cambia el valor resuelto en `docker compose config` tanto para `patient-service-db` como para `patient-service`.
- [x] `compose.yaml` no contiene las contraseñas literales `patient_password`, `billing_password` ni `auth_password`.
- [x] Sin `.env`, `docker compose config` falla indicando la variable obligatoria que falta.
- [x] Con `.env` completo, `docker compose up --build` deja los servicios saludables; `POST /api/v1/auth/login` con el admin de bootstrap devuelve 200 y `GET /api/v1/patients` sin token devuelve 401 y con token válido devuelve 200.
- [x] `./mvnw test` pasa en todos los módulos tras mover el datasource a `application.yaml`.
- [x] Con `docker compose up patient-service-db` y sin variables `DB_*`, `./mvnw -pl patient-service spring-boot:run` conecta a `localhost:5400` usando los defaults.
- [x] `infra/.env` e `infra/.env.example` ya no existen; ambos scripts referencian `$ROOT_DIR/.env`.
- [x] Sin `.env`, `deploy.sh` y `build-images.sh` terminan con error claro indicando `cp .env.example .env`.
- [x] Con `.env` y LocalStack Pro arrancado, `docker compose --env-file .env -f infra/compose.yaml up -d` levanta LocalStack, y `build-images.sh` + `deploy.sh` completan como en SPEC 02, imprimiendo el DNS del ALB.
- [x] El synth del CDK sin secretos en el entorno falla con un mensaje que nombra la variable faltante; con `.env` sintetiza la plantilla.
- [x] `README.md` contiene las secciones de prerequisitos, quickstart, catálogo de variables, claves JWT, LocalStack, ejemplos de API, tests y troubleshooting, sin valores secretos.
- [x] No hay `.env`, `infra/.env` ni `*.pem` versionados (`git ls-files` no los muestra).
- [x] Los ejemplos de `api-requests/` siguen funcionando sin cambios (la API no cambia).

## Decisions

- **Sí:** un único `.env` en la raíz. **No:** mantener `infra/.env`; duplicaba el contrato y obligaba a dos copias.
- **Sí:** el `.env` contiene secretos y configuración de LocalStack. **No:** hosts, URIs y puertos; esos los fijan compose y el CDK para no mezclar topología con secretos.
- **Sí:** obligatoriedad mixta: secretos con `${VAR:?}` y contraseñas de DB de desarrollo con defaults en `.env.example`. **No:** defaults silenciosos en compose para secretos.
- **Sí:** PEM multilínea entre comillas dobles en `.env`. **No:** base64 ni `export` desde `private.pem`; una sola fuente para compose y scripts.
- **Sí:** consolidar datasource en `application.yaml` con defaults de `localhost`. **No:** dejarlo repartido en `application-dev.yaml`; la ejecución directa con Maven necesita esos defaults.
- **Sí:** sin perfil `prod`. **No:** `application-prod.yaml`; AWS real queda fuera y LocalStack usa el perfil `dev`.
- **Sí:** CDK exige secretos con `requireEnv`. **No:** fallbacks literales para contraseñas; el synth debe fallar antes de desplegar algo inseguro.
- **Sí:** scripts cargan `.env` de la raíz y fallan si falta. **No:** fallback silencioso a `infra/.env`; se elimina la ambigüedad.
- **Sí:** README en inglés. **No:** READMEs por módulo; uno solo en la raíz cubre ambos caminos.
- **Sí:** LocalStack se arranca con `--env-file .env`. **No:** mover `infra/compose.yaml` a la raíz; Compose toma el directorio del archivo como proyecto y no leería el `.env` raíz.
- **Asumido por defecto:** puertos actuales (5400/5401/5402, 8080/8081/8082/9090, 9092, 6379), perfil `dev` en compose y CDK, y sin nuevas variables de tuning.

## Risks

| Risk | Mitigation |
|------|------------|
| Compose no interpreta PEM multilínea en `.env` | Validar con `docker compose config`; si falla, documentar el fallback `export JWT_PRIVATE_KEY="$(cat private.pem)"` antes de arrancar. |
| El usuario pega el PEM con `\n` literales | README muestra el formato exacto entre comillas dobles y una comprobación con `docker compose config`. |
| Mover el datasource a `application.yaml` altera perfiles | `application-test.yaml` ya sobrescribe datasource; se ejecuta `./mvnw test` y una prueba de `spring-boot:run`. |
| `docker compose -f infra/compose.yaml` no lee el `.env` raíz | README usa `--env-file .env`; se incluye en los criterios de aceptación. |
| Borrar `infra/.env` rompe flujos locales existentes | README indica copiar `.env.example` a la raíz; los scripts fallan con un mensaje que lo explica. |
| Secretos visibles en `docker compose config` o en el historial | No se comparte la salida; `.env` gitignored; el README usa placeholders y advierte no versionar claves. |
| LocalStack Pro sin token | `LOCALSTACK_AUTH_TOKEN` es obligatorio en `.env.example`; el error aparece al arrancar `infra/compose.yaml`. |

## What is **not** in this spec

- Despliegue en una cuenta AWS real.
- Perfil `prod` o `application-prod.yaml`.
- Secrets Manager, SSM o gestor externo de secretos.
- Cambios de topología, puertos o servicios.
- CI/CD, multi-entorno o automatización del README.
- READMEs por módulo.
- Codificación base64 de claves o script de generación.
- Cambios en la API o en la seguridad de los servicios.

Cada uno, si aterriza, va en su propia spec.
