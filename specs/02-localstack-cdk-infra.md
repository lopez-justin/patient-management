# SPEC 02 — Infraestructura local con AWS CDK en Java y LocalStack

> **Status:** Implemented
> **Depends on:** SPEC 01 (imagen y variables de `auth-service`); resto de servicios ya existentes en el repo
> **Date:** 2026-12-14
> **Objective:** Definir la infraestructura local del proyecto como una plantilla CloudFormation generada con AWS CDK en
> Java y desplegable en LocalStack mediante un script.

## Por qué existe esta spec

Hoy el stack local es `compose.yaml`: contenedores sueltos en una red bridge. Sirve para desarrollo rápido, pero no
reproduce la topología AWS (VPC, subredes, RDS, MSK, ElastiCache, ECS/Fargate, ALB, Cloud Map, CloudWatch Logs). Esta
spec añade un camino paralelo, sin retirar compose, que describe esa topología como código con AWS CDK v2 en Java,
sintetiza una única plantilla CloudFormation y la despliega en LocalStack Pro. Así se valida la infraestructura antes de
llevarla a una cuenta real y se mantiene compose como arranque rápido.

## Scope

**In:**

- Proyecto Maven independiente `infra/` (fuera del reactor) con AWS CDK v2 Java y Java 21. Sintetiza sin Node/CDK CLI
  mediante `App.synth()`.
- Stack único `patient-management-local` en `us-east-1`, cuenta LocalStack `000000000000`; plantilla en
  `infra/cdk.out/patient-management-local.template.json`.
- VPC `10.0.0.0/16` con 2 AZs y 4 subredes: públicas para el ALB; privadas aisladas (`natGateways: 0`) para RDS, MSK,
  ElastiCache y tareas ECS.
- 3 RDS PostgreSQL (`patient-db`, `billing-db`, `auth-db`), con las mismas databases/usuarios que compose.
- MSK `patient-kafka` (1 broker, listener PLAINTEXT 9092).
- ElastiCache Redis `patient-redis` (1 nodo, 6379).
- ECS cluster `patient-management-cluster` (Fargate) con 7 servicios: `api-gateway`, `auth-service`, `patient-service`,
  `billing-service`, `analytics-service`, `prometheus`, `grafana`.
- ALB público `patient-gateway-alb` (HTTP 80) → target group `api-gateway-tg` (8080); health check `/` con matcher
  `200-499`.
- Cloud Map: namespace privado `patient-management.local` y un servicio DNS por cada ECS service.
- CloudWatch Logs: `/ecs/patient-management/<service>` para cada tarea ECS, driver `awslogs`.
- Prometheus (`prom/prometheus`) y Grafana (`grafana/grafana` con datasource provisionado); efímeros, sin EFS; Grafana
  solo interno.
- `infra/scripts/build-images.sh`: crea repos ECR de forma idempotente, construye las 5 imágenes de app con
  `docker compose build`, prepara Grafana, obtiene Prometheus y hace push a LocalStack ECR.
- `infra/scripts/deploy.sh`: valida LocalStack, sintetiza, crea el bucket si falta, sube la plantilla, elimina y recrea
  el stack, espera `CREATE_COMPLETE` y muestra el DNS del ALB más reciente.
- `infra/.env.example` como contrato de variables; `.env` real gitignored.
- Añadir `.env` e `infra/cdk.out/` al `.gitignore`.

**Out of scope (para specs futuras):**

- Sustituir `compose.yaml`.
- Instrumentar apps con Actuator/Micrometer ni scrapear `/actuator/prometheus`; dashboards.
- Exponer Grafana/Prometheus por el ALB.
- HTTPS/ACM/Route 53/dominio/WAF.
- EFS o cualquier persistencia.
- Autoscaling, réplicas >1, blue/green, CI/CD, multi-entorno.
- Fallback a contenedores Kafka/Redis.
- Secrets Manager/SSM.
- Instalar o arrancar LocalStack; es un prerequisito.
- Cambios en el código de las aplicaciones.
- Despliegue en una cuenta AWS real.

## Data model

Esta spec no introduce datos de aplicación. Define el contrato de recursos y variables:

```yaml
stack: patient-management-local
region: us-east-1
account: "000000000000"
bucket: patient-management-cfn
template: infra/cdk.out/patient-management-local.template.json

vpc: 10.0.0.0/16
azs: [ us-east-1a, us-east-1b ]
subnets:
  public-a: 10.0.0.0/24
  public-b: 10.0.1.0/24
  private-a: 10.0.2.0/24
  private-b: 10.0.3.0/24

cloudmap:
  namespace: patient-management.local
  services:
    api-gateway: 8080
    auth-service: 8082
    patient-service: 8081
    billing-service: 9090
    analytics-service: 8080
    prometheus: 9090
    grafana: 3000

rds:
  - id: patient-db   # database patient_db / user patient_user
  - id: billing-db   # database billing_db / user billing_user
  - id: auth-db      # database auth_db    / user auth_user
  engine: postgres
  port: 5432

msk:
  id: patient-kafka
  brokers: 1
  port: 9092

elasticache:
  id: patient-redis
  port: 6379
```

Variables de entorno de las task definitions:

```text
DB común: DB_HOST=<endpoint RDS>, DB_PORT=5432, DB_NAME, DB_USERNAME, DB_PASSWORD,
          SPRING_PROFILES_ACTIVE=dev

auth-service: JWT_ISSUER=auth-service, JWT_KEY_ID=auth-key-1, JWT_PRIVATE_KEY, JWT_PUBLIC_KEY,
              BOOTSTRAP_ADMIN_USERNAME, BOOTSTRAP_ADMIN_PASSWORD

patient-service: BILLING_SERVICE_HOST=billing-service.patient-management.local,
                 BILLING_SERVICE_PORT=9090,
                 KAFKA_BOOTSTRAP_SERVERS=<broker PLAINTEXT de MSK>

analytics-service: KAFKA_BOOTSTRAP_SERVERS=<broker PLAINTEXT de MSK>

api-gateway: PATIENT_SERVICE_URI=http://patient-service.patient-management.local:8081,
             AUTH_SERVICE_URI=http://auth-service.patient-management.local:8082,
             AUTH_JWKS_URI=http://auth-service.patient-management.local:8082/api/v1/auth/.well-known/jwks.json,
             REDIS_HOST=<endpoint ElastiCache>, REDIS_PORT=6379,
             JWT_ISSUER=auth-service, JWT_CLOCK_SKEW=60s

billing-service: DB común

prometheus: configuración por defecto de la imagen (self-scrape)
grafana: GF_SECURITY_ADMIN_USER, GF_SECURITY_ADMIN_PASSWORD,
         datasource http://prometheus.patient-management.local:9090
```

Imágenes ECR:

```text
ECR_REGISTRY=000000000000.dkr.ecr.us-east-1.localstack.cloud
ECR_TAG=latest
<ECR_REGISTRY>/{api-gateway,auth-service,patient-service,billing-service,analytics-service,prometheus,grafana}:<ECR_TAG>
```

Contrato de `infra/.env` (el `.env.example` solo lleva placeholders):

```text
AWS_ENDPOINT_URL=http://localhost:4566
AWS_DEFAULT_REGION=us-east-1
AWS_ACCESS_KEY_ID=test
AWS_SECRET_ACCESS_KEY=test
ECR_REGISTRY=000000000000.dkr.ecr.us-east-1.localstack.cloud
ECR_TAG=latest
CFN_BUCKET=patient-management-cfn
STACK_NAME=patient-management-local
PATIENT_DB_PASSWORD=patient_password
BILLING_DB_PASSWORD=billing_password
AUTH_DB_PASSWORD=auth_password
JWT_PRIVATE_KEY=<PEM>
JWT_PUBLIC_KEY=<PEM>
BOOTSTRAP_ADMIN_USERNAME=admin
BOOTSTRAP_ADMIN_PASSWORD=<obligatoria>
GRAFANA_ADMIN_USER=admin
GRAFANA_ADMIN_PASSWORD=admin
```

`LOCALSTACK_AUTH_TOKEN` se exporta al arrancar LocalStack Pro; no lo usa `deploy.sh` y nunca se guarda en el repo.

## Implementation plan

1. Crear `infra/pom.xml` independiente (`aws-cdk-lib` 2.x, `constructs`, Java 21, `exec-maven-plugin`),
   `infra/.gitignore` (`target/`, `cdk.out/`, `.env`) e `InfraApp` que ejecuta `new App(...)` + `app.synth()` con
   `outdir=cdk.out`. Resultado: `./mvnw -f infra/pom.xml -q compile` y el synth generan una plantilla vacía sin Node.
2. Crear `infra/.env.example`, actualizar `.gitignore` y crear `infra/scripts/build-images.sh` +
   `infra/docker/grafana/Dockerfile` con el datasource provisionado. El script crea los 7 repos ECR, construye las 5
   apps con `docker compose build`, prepara Prometheus/Grafana y hace push. Resultado: `aws ecr describe-images` muestra
   las 7 imágenes en LocalStack.
3. Construir en `PatientManagementStack` la capa de red y datos: VPC con 2 AZs, subredes públicas/privadas aisladas sin
   NAT, security groups `alb-sg`/`ecs-sg`/`data-sg`, namespace Cloud Map, 3 RDS, MSK y ElastiCache. Resultado: el synth
   contiene esos recursos y el stack es desplegable.
4. Crear `infra/scripts/deploy.sh` (validación de LocalStack, synth, bucket, upload, delete/create, wait) que imprime el
   DNS del ALB más reciente si existe. Resultado: despliegue real de red y datos con `CREATE_COMPLETE`.
5. Añadir el cluster ECS, las task definitions y los 5 servicios de aplicación con logs `awslogs`, registro en Cloud Map
   y variables de entorno del contrato. Resultado: los 5 servicios arrancan y se resuelven por
   `*.patient-management.local`.
6. Añadir el ALB con su target group/listener apuntando a `api-gateway`, más las tareas de Prometheus y Grafana.
   Resultado: `deploy.sh` imprime el DNS del ALB y el flujo por el gateway funciona.

## Acceptance criteria

- [ ] `./mvnw -f infra/pom.xml -q compile` pasa y el synth genera `infra/cdk.out/patient-management-local.template.json`
  sin Node ni CDK CLI.
- [ ] La plantilla contiene 1 VPC, 4 subredes, 3 `AWS::RDS::DBInstance`, 1 `AWS::MSK::Cluster`, 1
  `AWS::ElastiCache::CacheCluster`, 1 `AWS::ECS::Cluster`, 7 `AWS::ECS::Service`, 1
  `AWS::ElasticLoadBalancingV2::LoadBalancer`, 1 target group, 1 listener, 1
  `AWS::ServiceDiscovery::PrivateDnsNamespace`, 7 log groups y sus roles IAM.
- [ ] `build-images.sh` es idempotente: crea los 7 repos ECR si faltan, construye y sube las 7 imágenes, y una segunda
  ejecución termina sin error actualizando `latest`.
- [ ] `deploy.sh` termina con error claro y sin crear bucket ni stack cuando LocalStack no responde.
- [ ] Con LocalStack Pro arrancado e `infra/.env` definido, `deploy.sh` crea `patient-management-cfn` si falta, sube la
  plantilla, elimina cualquier `patient-management-local` previo, lo crea, espera `CREATE_COMPLETE` e imprime el
  `DNSName` del ALB más reciente, idéntico al de `aws elbv2 describe-load-balancers`.
- [ ] Re-ejecutar `deploy.sh` borra y recrea el stack sin error e imprime el nuevo DNS del ALB.
- [ ] Los 7 servicios ECS alcanzan `desiredCount=1` con tareas en ejecución y cada uno escribe en
  `/ecs/patient-management/<service>`.
- [ ] El namespace `patient-management.local` resuelve cada servicio registrado; las variables de las tareas usan esos
  nombres para llamadas internas y los endpoints de RDS/MSK/ElastiCache para datos.
- [ ] `POST http://<alb-dns>/api/v1/auth/login` con el admin de bootstrap devuelve 200 con tokens; contraseña incorrecta
  devuelve 401.
- [ ] `GET http://<alb-dns>/api/v1/patients` sin token devuelve 401; con token válido enruta a `patient-service`.
- [ ] La tarea de Prometheus corre en 9090 con su configuración de self-scrape; la de Grafana corre en 3000 con
  datasource provisionado a `http://prometheus.patient-management.local:9090`.
- [ ] `compose.yaml` sigue intacto y `docker compose up` sigue funcionando.
- [ ] No hay secretos en git: `.env` está ignorado, `.env.example` solo tiene placeholders y `LOCALSTACK_AUTH_TOKEN`
  /claves JWT provienen del entorno.

## Decisions

- **Sí:** convivir con `compose.yaml`. **No:** reemplazarlo; compose sigue siendo el arranque rápido y esta spec es el
  camino "AWS-like".
- **Sí:** un único stack `patient-management-local`. **No:** varios stacks; el requisito es borrar/recrear "el stack" y
  leer el último ALB.
- **Sí:** 3 RDS separadas. **No:** 1 RDS con 3 databases; RDS crea una sola database y añadir las otras exige custom
  resource/Lambda, más superficie en LocalStack.
- **Sí:** MSK y ElastiCache gestionados, sin fallback. **No:** Kafka/Redis en ECS; se pidieron explícitamente y el
  fallback duplicaría caminos.
- **Sí:** proyecto Maven independiente `infra/` fuera del reactor, invocado con `./mvnw -f infra/pom.xml`. **No:**
  módulo del reactor; las dependencias de CDK no deben entrar en el build de las apps.
- **Sí:** synth con `App.synth()` desde Java. **No:** CDK CLI/Node; la plantilla se genera solo con Java/Maven y es
  determinista.
- **Sí:** `build-images.sh` separado de `deploy.sh`. **No:** construir y pushear dentro de `deploy.sh`; se separa el
  build lento del despliegue repetible.
- **Sí:** repos ECR gestionados por `build-images.sh`. **No:** repos en CloudFormation; las imágenes deben existir antes
  de que ECS arranque y borrar el stack no debe borrar las imágenes.
- **Sí:** imágenes referenciadas por `ECR_REGISTRY`/`ECR_TAG` de `.env` y `ContainerImage.fromRegistry`. **No:**
  `fromEcrRepository` con el URI real de AWS, que no coincide con el registry de LocalStack.
- **Sí:** ALB público solo para `api-gateway`. **No:** exponer Grafana/Prometheus; el requisito es un balanceador para
  API Gateway y Grafana queda interno por Cloud Map.
- **Sí:** `.env` → variables de entorno ECS. **No:** SSM/Secrets Manager; paridad con compose y menos servicios que
  verificar en LocalStack.
- **Sí:** Prometheus/Grafana efímeros, sin EFS. **No:** persistencia; es infra local y el stack se recrea a menudo.
- **Sí:** Prometheus con su config por defecto (self-scrape) y Grafana con datasource provisionado en una imagen propia
  `infra/docker/grafana`. **No:** instrumentar las apps (spec futura).
- **Sí:** health check del ALB `HTTP /` con matcher `200-499`. **No:** añadir Actuator al gateway solo para el health
  check; el 404 de `/` demuestra que el proceso responde.
- **Sí:** subredes privadas aisladas sin NAT para datos y tareas; ALB en públicas. **No:** NAT gateway; coste y
  complejidad innecesarios en local. Si LocalStack no resuelve endpoints desde privadas, se moverán las tareas a
  públicas con IP pública como ajuste localizado.
- **Sí:** `deploy.sh` asume LocalStack Pro ya arrancado. **No:** instalarlo/arrancarlo desde el script; el CLI no está
  instalado y el token se gestiona fuera del repo.
- **Asumido por defecto:** región `us-east-1`, cuenta `000000000000`, bucket `patient-management-cfn`, stack
  `patient-management-local`, tag `latest`, credenciales de DB como compose, CPU/memoria 512/1024 para servicios Java y
  256/512 para Prometheus/Grafana.

## Risks

| Risk                                                                                           | Mitigation                                                                                                                                        |
|------------------------------------------------------------------------------------------------|---------------------------------------------------------------------------------------------------------------------------------------------------|
| La versión de LocalStack no soporta RDS/MSK/ElastiCache/ECS/Cloud Map/ELBv2, o el trial caduca | Verificar los servicios con `aws` antes del primer despliegue; el token va por entorno y no al repo; los fallos se leen en los eventos del stack. |
| Las tareas Fargate no resuelven endpoints de RDS/MSK/ElastiCache dentro de LocalStack          | Probar la conectividad en el primer despliegue; si falla, mover las tareas a subredes públicas con IP pública o usar el host de LocalStack.       |
| El registry real de LocalStack no coincide con `ECR_REGISTRY` y ECS no puede hacer pull        | `build-images.sh` obtiene el `repositoryUri` con `aws ecr describe-repositories`; si el host difiere, se ajusta `ECR_REGISTRY` en `.env`.         |
| LocalStack tarda en arrancar RDS/MSK y los servicios Spring fallan al inicio                   | `DependsOn` de las task definitions sobre los recursos de datos y reinicio de tareas ECS; revisar logs de arranque.                               |
| El DNS del ALB de LocalStack no resuelve directamente desde el host                            | Usar el hostname `*.elb.localhost.localstack.cloud` o `curl --resolve`; el script imprime el `DNSName` exacto.                                    |
| `deploy.sh` borra el stack y con él los datos locales de RDS                                   | Es el comportamiento pedido; bucket y stack son configurables y el script lo advierte.                                                            |
| Secretos en `.env` (clave privada JWT)                                                         | `.env` gitignored; `.env.example` solo placeholders; nunca se imprime el contenido.                                                               |
| Builds lentos (5 imágenes Maven multi-stage)                                                   | `build-images.sh` separado y re-ejecutable; se usa la caché de Docker.                                                                            |
| Grafana/Prometheus pierden historial al recrear tareas                                         | Aceptado; persistencia EFS queda fuera de alcance.                                                                                                |

## What is **not** in this spec

- Sustituir `compose.yaml`.
- Instrumentar apps con Actuator/Micrometer ni dashboards de métricas.
- Exponer Grafana o Prometheus por el ALB.
- HTTPS/ACM/Route 53/dominio/WAF.
- EFS o cualquier persistencia.
- Autoscaling, réplicas, blue/green, CI/CD o multi-entorno.
- Fallback a Kafka/Redis en contenedores.
- Secrets Manager/SSM.
- Instalar o arrancar LocalStack.
- Cambios en código de las aplicaciones.
- Despliegue en una cuenta AWS real.

Cada uno, si aterriza, va en su propia spec.
