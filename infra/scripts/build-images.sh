#!/usr/bin/env bash
set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
INFRA_DIR="$(cd "$SCRIPT_DIR/.." && pwd)"
ROOT_DIR="$(cd "$INFRA_DIR/.." && pwd)"

if [[ ! -f "$ROOT_DIR/.env" ]]; then
    echo "ERROR: falta $ROOT_DIR/.env. Ejecuta: cp .env.example .env" >&2
    exit 1
fi

set -a
# shellcheck disable=SC1091
source "$ROOT_DIR/.env"
set +a

: "${AWS_ENDPOINT_URL:=http://localhost:4566}"
: "${AWS_DEFAULT_REGION:=us-east-1}"
: "${AWS_ACCESS_KEY_ID:=test}"
: "${AWS_SECRET_ACCESS_KEY:=test}"
: "${ECR_REGISTRY:=000000000000.dkr.ecr.us-east-1.localhost.localstack.cloud:4566}"
: "${ECR_TAG:=latest}"
export AWS_ACCESS_KEY_ID AWS_SECRET_ACCESS_KEY

AWS_OPTS=(--endpoint-url "$AWS_ENDPOINT_URL" --region "$AWS_DEFAULT_REGION")

REPOS=(api-gateway auth-service patient-service billing-service analytics-service prometheus grafana)
APPS=(api-gateway auth-service patient-service billing-service analytics-service)

if ! aws "${AWS_OPTS[@]}" ecr describe-repositories >/dev/null 2>&1; then
    echo "ERROR: LocalStack ECR no responde en $AWS_ENDPOINT_URL. ¿Está LocalStack arrancado?" >&2
    exit 1
fi

for repo in "${REPOS[@]}"; do
    if ! aws "${AWS_OPTS[@]}" ecr describe-repositories --repository-names "$repo" >/dev/null 2>&1; then
        echo "Creando repositorio ECR $repo"
        aws "${AWS_OPTS[@]}" ecr create-repository --repository-name "$repo" >/dev/null
    fi
done

echo "Construyendo imágenes de aplicación con docker compose"
docker compose -f "$ROOT_DIR/compose.yaml" build "${APPS[@]}"

echo "Construyendo imagen de Grafana con datasource provisionado"
docker build -t grafana:local "$INFRA_DIR/docker/grafana"

echo "Obteniendo imagen de Prometheus"
docker pull prom/prometheus:latest

aws "${AWS_OPTS[@]}" ecr get-login-password \
    | docker login --username AWS --password-stdin "$ECR_REGISTRY"

push_image() {
    local repo="$1" src="$2"
    echo "Subiendo $repo -> $ECR_REGISTRY/$repo:$ECR_TAG"
    docker tag "$src" "$ECR_REGISTRY/$repo:$ECR_TAG"
    docker push "$ECR_REGISTRY/$repo:$ECR_TAG"
}

for repo in "${APPS[@]}"; do
    push_image "$repo" "$repo:latest"
done
push_image prometheus prom/prometheus:latest
push_image grafana grafana:local

echo "Imágenes publicadas en $ECR_REGISTRY con tag $ECR_TAG"
