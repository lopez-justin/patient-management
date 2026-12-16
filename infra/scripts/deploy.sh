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
: "${CFN_BUCKET:=patient-management-cfn}"
: "${STACK_NAME:=patient-management-local}"
export AWS_ACCESS_KEY_ID AWS_SECRET_ACCESS_KEY

AWS_OPTS=(--endpoint-url "$AWS_ENDPOINT_URL" --region "$AWS_DEFAULT_REGION")

if ! aws "${AWS_OPTS[@]}" sts get-caller-identity >/dev/null 2>&1; then
    echo "ERROR: LocalStack no responde en $AWS_ENDPOINT_URL. ¿Está LocalStack Pro arrancado?" >&2
    exit 1
fi

echo "Sintetizando plantilla con CDK"
"$ROOT_DIR/mvnw" -f "$INFRA_DIR/pom.xml" -q compile exec:java

TEMPLATE="$INFRA_DIR/cdk.out/patient-management-local.template.json"
TEMPLATE_KEY="patient-management-local.template.json"

if ! aws "${AWS_OPTS[@]}" s3api head-bucket --bucket "$CFN_BUCKET" >/dev/null 2>&1; then
    echo "Creando bucket $CFN_BUCKET"
    aws "${AWS_OPTS[@]}" s3api create-bucket --bucket "$CFN_BUCKET" >/dev/null
fi

echo "Subiendo $TEMPLATE_KEY a s3://$CFN_BUCKET"
aws "${AWS_OPTS[@]}" s3 cp "$TEMPLATE" "s3://$CFN_BUCKET/$TEMPLATE_KEY" >/dev/null

if aws "${AWS_OPTS[@]}" cloudformation describe-stacks --stack-name "$STACK_NAME" >/dev/null 2>&1; then
    echo "Aviso: se eliminará el stack $STACK_NAME y sus datos locales (RDS incluido)"
    aws "${AWS_OPTS[@]}" cloudformation delete-stack --stack-name "$STACK_NAME"
    aws "${AWS_OPTS[@]}" cloudformation wait stack-delete-complete --stack-name "$STACK_NAME"
fi

echo "Creando stack $STACK_NAME"
aws "${AWS_OPTS[@]}" cloudformation create-stack \
    --stack-name "$STACK_NAME" \
    --template-url "${AWS_ENDPOINT_URL%/}/$CFN_BUCKET/$TEMPLATE_KEY" \
    --capabilities CAPABILITY_IAM CAPABILITY_NAMED_IAM >/dev/null

if ! aws "${AWS_OPTS[@]}" cloudformation wait stack-create-complete --stack-name "$STACK_NAME"; then
    echo "ERROR: el stack $STACK_NAME falló al crearse" >&2
    aws "${AWS_OPTS[@]}" cloudformation describe-stack-events \
        --stack-name "$STACK_NAME" \
        --query 'StackEvents[?contains(ResourceStatus, `FAILED`)].[LogicalResourceId,ResourceStatusReason]' \
        --output table >&2
    exit 1
fi

echo "Stack $STACK_NAME creado (CREATE_COMPLETE)"

ALB_DNS="$(aws "${AWS_OPTS[@]}" elbv2 describe-load-balancers \
    --query 'sort_by(LoadBalancers, &CreatedTime)[-1].DNSName' --output text 2>/dev/null || true)"
if [[ -n "$ALB_DNS" && "$ALB_DNS" != "None" ]]; then
    echo "ALB DNS: $ALB_DNS"
else
    echo "No hay ALB desplegado todavía"
fi
