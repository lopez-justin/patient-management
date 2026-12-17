package com.patientmanagement.infra;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import software.amazon.awscdk.BootstraplessSynthesizer;
import software.amazon.awscdk.CfnCustomResource;
import software.amazon.awscdk.Duration;
import software.amazon.awscdk.Environment;
import software.amazon.awscdk.RemovalPolicy;
import software.amazon.awscdk.SecretValue;
import software.amazon.awscdk.Stack;
import software.amazon.awscdk.StackProps;
import software.amazon.awscdk.Token;
import software.amazon.awscdk.services.ec2.InstanceClass;
import software.amazon.awscdk.services.ec2.InstanceSize;
import software.amazon.awscdk.services.ec2.InstanceType;
import software.amazon.awscdk.services.ec2.IpAddresses;
import software.amazon.awscdk.services.ec2.Peer;
import software.amazon.awscdk.services.ec2.Port;
import software.amazon.awscdk.services.ec2.SecurityGroup;
import software.amazon.awscdk.services.ec2.SubnetConfiguration;
import software.amazon.awscdk.services.ec2.SubnetSelection;
import software.amazon.awscdk.services.ec2.SubnetType;
import software.amazon.awscdk.services.ec2.Vpc;
import software.amazon.awscdk.services.ecs.AwsLogDriverProps;
import software.amazon.awscdk.services.ecs.CloudMapOptions;
import software.amazon.awscdk.services.ecs.Cluster;
import software.amazon.awscdk.services.ecs.ContainerDefinitionOptions;
import software.amazon.awscdk.services.ecs.ContainerImage;
import software.amazon.awscdk.services.ecs.FargateService;
import software.amazon.awscdk.services.ecs.FargateTaskDefinition;
import software.amazon.awscdk.services.ecs.LoadBalancerTargetOptions;
import software.amazon.awscdk.services.ecs.LogDriver;
import software.amazon.awscdk.services.ecs.PortMapping;
import software.amazon.awscdk.services.elasticache.CfnCacheCluster;
import software.amazon.awscdk.services.elasticache.CfnSubnetGroup;
import software.amazon.awscdk.services.elasticloadbalancingv2.ApplicationListener;
import software.amazon.awscdk.services.elasticloadbalancingv2.ApplicationLoadBalancer;
import software.amazon.awscdk.services.elasticloadbalancingv2.ApplicationProtocol;
import software.amazon.awscdk.services.elasticloadbalancingv2.ApplicationTargetGroup;
import software.amazon.awscdk.services.elasticloadbalancingv2.HealthCheck;
import software.amazon.awscdk.services.elasticloadbalancingv2.TargetType;
import software.amazon.awscdk.services.iam.CfnRole;
import software.amazon.awscdk.services.iam.ManagedPolicy;
import software.amazon.awscdk.services.iam.Role;
import software.amazon.awscdk.services.iam.ServicePrincipal;
import software.amazon.awscdk.services.lambda.CfnFunction;
import software.amazon.awscdk.services.logs.LogGroup;
import software.amazon.awscdk.services.msk.CfnCluster;
import software.amazon.awscdk.services.rds.Credentials;
import software.amazon.awscdk.services.rds.DatabaseInstance;
import software.amazon.awscdk.services.rds.DatabaseInstanceEngine;
import software.amazon.awscdk.services.rds.PostgresEngineVersion;
import software.amazon.awscdk.services.rds.PostgresInstanceEngineProps;
import software.amazon.awscdk.services.servicediscovery.DnsRecordType;
import software.amazon.awscdk.services.servicediscovery.PrivateDnsNamespace;
import software.constructs.Construct;

public class PatientManagementStack extends Stack {

    private final Vpc vpc;
    private final SecurityGroup albSg;
    private final SecurityGroup ecsSg;
    private final SecurityGroup dataSg;
    private final PrivateDnsNamespace namespace;
    private final DatabaseInstance patientDb;
    private final DatabaseInstance billingDb;
    private final DatabaseInstance authDb;
    private final CfnCluster kafka;
    private final CfnCacheCluster redis;
    private final Cluster ecsCluster;
    private final FargateService apiGateway;

    public PatientManagementStack(Construct scope, String id) {
        super(scope, id, StackProps.builder()
                .env(Environment.builder().account("000000000000").region("us-east-1").build())
                .synthesizer(new BootstraplessSynthesizer())
                .build());

        vpc = Vpc.Builder.create(this, "vpc")
                .ipAddresses(IpAddresses.cidr("10.0.0.0/16"))
                .availabilityZones(List.of("us-east-1a", "us-east-1b"))
                .natGateways(0)
                .subnetConfiguration(List.of(
                        SubnetConfiguration.builder()
                                .name("public")
                                .subnetType(SubnetType.PUBLIC)
                                .cidrMask(24)
                                .build(),
                        SubnetConfiguration.builder()
                                .name("private")
                                .subnetType(SubnetType.PRIVATE_ISOLATED)
                                .cidrMask(24)
                                .build()))
                .build();

        albSg = SecurityGroup.Builder.create(this, "alb-sg")
                .vpc(vpc)
                .securityGroupName("alb-sg")
                .description("Acceso publico al ALB")
                .build();
        albSg.addIngressRule(Peer.anyIpv4(), Port.tcp(80), "HTTP publico");

        ecsSg = SecurityGroup.Builder.create(this, "ecs-sg")
                .vpc(vpc)
                .securityGroupName("ecs-sg")
                .description("Tareas ECS")
                .build();
        ecsSg.addIngressRule(albSg, Port.tcp(8080), "ALB hacia api-gateway");
        ecsSg.addIngressRule(ecsSg, Port.allTraffic(), "Trafico interno entre tareas");

        dataSg = SecurityGroup.Builder.create(this, "data-sg")
                .vpc(vpc)
                .securityGroupName("data-sg")
                .description("RDS, MSK y ElastiCache")
                .build();
        dataSg.addIngressRule(ecsSg, Port.tcp(5432), "PostgreSQL desde ECS");
        dataSg.addIngressRule(ecsSg, Port.tcp(9092), "Kafka desde ECS");
        dataSg.addIngressRule(ecsSg, Port.tcp(6379), "Redis desde ECS");

        namespace = PrivateDnsNamespace.Builder.create(this, "namespace")
                .name("patient-management.local")
                .vpc(vpc)
                .build();

        patientDb = postgres("patient-db", "patient_db", "patient_user",
                requireEnv("PATIENT_DB_PASSWORD"));
        billingDb = postgres("billing-db", "billing_db", "billing_user",
                requireEnv("BILLING_DB_PASSWORD"));
        authDb = postgres("auth-db", "auth_db", "auth_user",
                requireEnv("AUTH_DB_PASSWORD"));

        kafka = CfnCluster.Builder.create(this, "patient-kafka")
                .clusterName("patient-kafka")
                .kafkaVersion("3.6.0")
                .numberOfBrokerNodes(2)
                .brokerNodeGroupInfo(CfnCluster.BrokerNodeGroupInfoProperty.builder()
                        .clientSubnets(privateSubnetIds())
                        .securityGroups(List.of(dataSg.getSecurityGroupId()))
                        .instanceType("kafka.t3.small")
                        .build())
                .build();

        CfnSubnetGroup redisSubnets = CfnSubnetGroup.Builder.create(this, "patient-redis-subnet-group")
                .description("Subredes privadas de patient-redis")
                .subnetIds(privateSubnetIds())
                .cacheSubnetGroupName("patient-redis-subnet-group")
                .build();

        redis = CfnCacheCluster.Builder.create(this, "patient-redis")
                .clusterName("patient-redis")
                .engine("redis")
                .cacheNodeType("cache.t3.micro")
                .numCacheNodes(1)
                .port(6379)
                .cacheSubnetGroupName(redisSubnets.getRef())
                .vpcSecurityGroupIds(List.of(dataSg.getSecurityGroupId()))
                .build();

        ecsCluster = Cluster.Builder.create(this, "patient-management-cluster")
                .clusterName("patient-management-cluster")
                .vpc(vpc)
                .build();

        String kafkaBrokers = kafkaBootstrapBrokers();

        apiGateway = addService("api-gateway", 8080, Map.of(
                "PATIENT_SERVICE_URI", "http://patient-service.patient-management.local:8081",
                "AUTH_SERVICE_URI", "http://auth-service.patient-management.local:8082",
                "AUTH_JWKS_URI", "http://auth-service.patient-management.local:8082/api/v1/auth/.well-known/jwks.json",
                "REDIS_HOST", redis.getAttrRedisEndpointAddress(),
                "REDIS_PORT", redis.getAttrRedisEndpointPort(),
                "JWT_ISSUER", "auth-service",
                "JWT_CLOCK_SKEW", "60s"));

        addService("auth-service", 8082, withDb(authDb, "auth_db", "auth_user",
                requireEnv("AUTH_DB_PASSWORD"), Map.of(
                        "JWT_ISSUER", "auth-service",
                        "JWT_KEY_ID", "auth-key-1",
                        "JWT_PRIVATE_KEY", requireEnv("JWT_PRIVATE_KEY"),
                        "JWT_PUBLIC_KEY", requireEnv("JWT_PUBLIC_KEY"),
                        "BOOTSTRAP_ADMIN_USERNAME", env("BOOTSTRAP_ADMIN_USERNAME", "admin"),
                        "BOOTSTRAP_ADMIN_PASSWORD", requireEnv("BOOTSTRAP_ADMIN_PASSWORD"))));

        addService("patient-service", 8081, withDb(patientDb, "patient_db", "patient_user",
                requireEnv("PATIENT_DB_PASSWORD"), Map.of(
                        "BILLING_SERVICE_HOST", "billing-service.patient-management.local",
                        "BILLING_SERVICE_PORT", "9090",
                        "JAVA_TOOL_OPTIONS", "-Djava.net.preferIPv4Stack=true",
                        "KAFKA_BOOTSTRAP_SERVERS", kafkaBrokers)));

        addService("billing-service", 9090, withDb(billingDb, "billing_db", "billing_user",
                requireEnv("BILLING_DB_PASSWORD"), Map.of()));

        addService("analytics-service", 8080, Map.of(
                "SPRING_PROFILES_ACTIVE", "dev",
                "KAFKA_BOOTSTRAP_SERVERS", kafkaBrokers));

        addService("prometheus", 9090, Map.of());

        addService("grafana", 3000, Map.of(
                "GF_SECURITY_ADMIN_USER", env("GRAFANA_ADMIN_USER", "admin"),
                "GF_SECURITY_ADMIN_PASSWORD", requireEnv("GRAFANA_ADMIN_PASSWORD")));

        ApplicationLoadBalancer alb = ApplicationLoadBalancer.Builder.create(this, "patient-gateway-alb")
                .loadBalancerName("patient-gateway-alb")
                .vpc(vpc)
                .internetFacing(true)
                .securityGroup(albSg)
                .vpcSubnets(SubnetSelection.builder().subnetType(SubnetType.PUBLIC).build())
                .build();

        ApplicationTargetGroup targetGroup = ApplicationTargetGroup.Builder.create(this, "api-gateway-tg")
                .targetGroupName("api-gateway-tg")
                .vpc(vpc)
                .port(8080)
                .protocol(ApplicationProtocol.HTTP)
                .targetType(TargetType.IP)
                .healthCheck(HealthCheck.builder().path("/").healthyHttpCodes("200-499").build())
                .build();

        targetGroup.addTarget(apiGateway.loadBalancerTarget(LoadBalancerTargetOptions.builder()
                .containerName("api-gateway")
                .containerPort(8080)
                .build()));

        ApplicationListener.Builder.create(this, "api-gateway-listener")
                .loadBalancer(alb)
                .port(80)
                .protocol(ApplicationProtocol.HTTP)
                .defaultTargetGroups(List.of(targetGroup))
                .build();
    }

    private String kafkaBootstrapBrokers() {
        String code = """
                import json
                import os
                import urllib.request
                import boto3

                def handler(event, context):
                    try:
                        if event['RequestType'] == 'Delete':
                            data = {}
                        else:
                            client = boto3.client('kafka', endpoint_url=os.environ.get('AWS_ENDPOINT_URL'))
                            brokers = client.get_bootstrap_brokers(
                                ClusterArn=event['ResourceProperties']['ClusterArn'])
                            key = next((k for k in (
                                'BootstrapBrokerString',
                                'BootstrapBrokerStringTls',
                                'BootstrapBrokerStringSaslScram',
                                'BootstrapBrokerStringSaslIam',
                            ) if brokers.get(k)), None)
                            if not key:
                                raise RuntimeError('No bootstrap broker in ' + str(list(brokers.keys())))
                            data = {'BootstrapBrokerString': brokers[key]}
                        send(event, 'SUCCESS', data)
                    except Exception as error:
                        send(event, 'FAILED', {}, str(error))

                def send(event, status, data, reason=''):
                    body = json.dumps({
                        'Status': status,
                        'Reason': reason,
                        'PhysicalResourceId': event.get('PhysicalResourceId', 'patient-kafka-bootstrap'),
                        'StackId': event['StackId'],
                        'RequestId': event['RequestId'],
                        'LogicalResourceId': event['LogicalResourceId'],
                        'Data': data,
                    }).encode('utf-8')
                    request = urllib.request.Request(
                        event['ResponseURL'], data=body, method='PUT',
                        headers={'Content-Type': '', 'Content-Length': str(len(body))})
                    urllib.request.urlopen(request)
                """;

        CfnRole role = CfnRole.Builder.create(this, "kafka-brokers-role")
                .roleName("patient-kafka-brokers")
                .assumeRolePolicyDocument(Map.<String, Object>of(
                        "Version", "2012-10-17",
                        "Statement", List.<Object>of(Map.<String, Object>of(
                                "Effect", "Allow",
                                "Principal", Map.<String, Object>of("Service", "lambda.amazonaws.com"),
                                "Action", "sts:AssumeRole"))))
                .policies(List.of(CfnRole.PolicyProperty.builder()
                        .policyName("kafka-brokers")
                        .policyDocument(Map.<String, Object>of(
                                "Version", "2012-10-17",
                                "Statement", List.<Object>of(Map.<String, Object>of(
                                        "Effect", "Allow",
                                        "Action", List.of(
                                                "kafka:GetBootstrapBrokers",
                                                "logs:CreateLogGroup",
                                                "logs:CreateLogStream",
                                                "logs:PutLogEvents"),
                                        "Resource", "*"))))
                        .build()))
                .build();

        CfnFunction function = CfnFunction.Builder.create(this, "kafka-brokers-function")
                .runtime("python3.12")
                .handler("index.handler")
                .timeout(60)
                .role(role.getAttrArn())
                .code(CfnFunction.CodeProperty.builder().zipFile(code).build())
                .build();

        CfnCustomResource brokers = CfnCustomResource.Builder.create(this, "kafka-bootstrap-brokers")
                .serviceToken(function.getAttrArn())
                .build();
        brokers.addPropertyOverride("ClusterArn", kafka.getAttrArn());
        return Token.asString(brokers.getAtt("BootstrapBrokerString"));
    }

    private FargateService addService(String name, int port, Map<String, String> environment) {
        LogGroup logGroup = LogGroup.Builder.create(this, name + "-logs")
                .logGroupName("/ecs/patient-management/" + name)
                .removalPolicy(RemovalPolicy.DESTROY)
                .build();

        Role executionRole = Role.Builder.create(this, name + "-execution-role")
                .roleName(name + "-execution-role")
                .assumedBy(ServicePrincipal.Builder.create("ecs-tasks.amazonaws.com").build())
                .managedPolicies(List.of(
                        ManagedPolicy.fromAwsManagedPolicyName("service-role/AmazonECSTaskExecutionRolePolicy")))
                .build();
        Role taskRole = Role.Builder.create(this, name + "-task-role")
                .roleName(name + "-task-role")
                .assumedBy(ServicePrincipal.Builder.create("ecs-tasks.amazonaws.com").build())
                .build();

        FargateTaskDefinition taskDefinition = FargateTaskDefinition.Builder.create(this, name + "-task")
                .cpu(512)
                .memoryLimitMiB(1024)
                .taskRole(taskRole)
                .executionRole(executionRole)
                .build();

        String image = env("ECR_REGISTRY", "000000000000.dkr.ecr.us-east-1.localhost.localstack.cloud:4566")
                + "/" + name + ":" + env("ECR_TAG", "latest");

        taskDefinition.addContainer(name, ContainerDefinitionOptions.builder()
                .image(ContainerImage.fromRegistry(image))
                .environment(environment)
                .logging(LogDriver.awsLogs(AwsLogDriverProps.builder()
                        .logGroup(logGroup)
                        .streamPrefix(name)
                        .build()))
                .portMappings(List.of(PortMapping.builder().containerPort(port).build()))
                .build());

        return FargateService.Builder.create(this, name + "-service")
                .cluster(ecsCluster)
                .serviceName(name)
                .taskDefinition(taskDefinition)
                .desiredCount(1)
                .securityGroups(List.of(ecsSg))
                .vpcSubnets(SubnetSelection.builder().subnetType(SubnetType.PRIVATE_ISOLATED).build())
                .assignPublicIp(false)
                .cloudMapOptions(CloudMapOptions.builder()
                        .cloudMapNamespace(namespace)
                        .name(name)
                        .dnsRecordType(DnsRecordType.A)
                        .dnsTtl(Duration.seconds(10))
                        .containerPort(port)
                        .build())
                .build();
    }

    private static Map<String, String> withDb(DatabaseInstance db, String database, String user, String password,
            Map<String, String> extra) {
        Map<String, String> environment = new LinkedHashMap<>();
        environment.put("DB_HOST", db.getDbInstanceEndpointAddress());
        environment.put("DB_PORT", db.getDbInstanceEndpointPort());
        environment.put("DB_NAME", database);
        environment.put("DB_USERNAME", user);
        environment.put("DB_PASSWORD", password);
        environment.put("SPRING_PROFILES_ACTIVE", "dev");
        environment.putAll(extra);
        return environment;
    }

    private DatabaseInstance postgres(String id, String database, String user, String password) {
        // shortcut: contraseña en claro en la plantilla (sin Secrets Manager por decisión de la spec)
        return DatabaseInstance.Builder.create(this, id)
                .engine(DatabaseInstanceEngine.postgres(PostgresInstanceEngineProps.builder()
                        .version(PostgresEngineVersion.VER_17)
                        .build()))
                .instanceType(InstanceType.of(InstanceClass.BURSTABLE3, InstanceSize.MICRO))
                .vpc(vpc)
                .vpcSubnets(SubnetSelection.builder().subnetType(SubnetType.PRIVATE_ISOLATED).build())
                .securityGroups(List.of(dataSg))
                .databaseName(database)
                .credentials(Credentials.fromPassword(user, SecretValue.unsafePlainText(password)))
                .publiclyAccessible(false)
                .backupRetention(Duration.days(0))
                .deleteAutomatedBackups(true)
                .removalPolicy(RemovalPolicy.DESTROY)
                .build();
    }

    private List<String> privateSubnetIds() {
        return vpc.selectSubnets(SubnetSelection.builder()
                        .subnetType(SubnetType.PRIVATE_ISOLATED)
                        .build())
                .getSubnetIds();
    }

    private static String env(String key, String fallback) {
        String value = System.getenv(key);
        return value == null || value.isBlank() ? fallback : value;
    }

    private static String requireEnv(String key) {
        String value = System.getenv(key);
        if (value == null || value.isBlank()) {
            throw new IllegalStateException("Falta la variable de entorno obligatoria: " + key);
        }
        return value;
    }

    public Vpc getVpc() {
        return vpc;
    }

    public SecurityGroup getAlbSg() {
        return albSg;
    }

    public SecurityGroup getEcsSg() {
        return ecsSg;
    }

    public SecurityGroup getDataSg() {
        return dataSg;
    }

    public PrivateDnsNamespace getNamespace() {
        return namespace;
    }

    public DatabaseInstance getPatientDb() {
        return patientDb;
    }

    public DatabaseInstance getBillingDb() {
        return billingDb;
    }

    public DatabaseInstance getAuthDb() {
        return authDb;
    }

    public CfnCluster getKafka() {
        return kafka;
    }

    public CfnCacheCluster getRedis() {
        return redis;
    }

    public Cluster getEcsCluster() {
        return ecsCluster;
    }

    public FargateService getApiGateway() {
        return apiGateway;
    }
}
