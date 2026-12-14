package com.patientmanagement.infra;

import java.util.List;

import software.amazon.awscdk.BootstraplessSynthesizer;
import software.amazon.awscdk.Duration;
import software.amazon.awscdk.Environment;
import software.amazon.awscdk.RemovalPolicy;
import software.amazon.awscdk.SecretValue;
import software.amazon.awscdk.Stack;
import software.amazon.awscdk.StackProps;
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
import software.amazon.awscdk.services.elasticache.CfnCacheCluster;
import software.amazon.awscdk.services.elasticache.CfnSubnetGroup;
import software.amazon.awscdk.services.msk.CfnCluster;
import software.amazon.awscdk.services.rds.Credentials;
import software.amazon.awscdk.services.rds.DatabaseInstance;
import software.amazon.awscdk.services.rds.DatabaseInstanceEngine;
import software.amazon.awscdk.services.rds.PostgresEngineVersion;
import software.amazon.awscdk.services.rds.PostgresInstanceEngineProps;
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
                env("PATIENT_DB_PASSWORD", "patient_password"));
        billingDb = postgres("billing-db", "billing_db", "billing_user",
                env("BILLING_DB_PASSWORD", "billing_password"));
        authDb = postgres("auth-db", "auth_db", "auth_user",
                env("AUTH_DB_PASSWORD", "auth_password"));

        kafka = CfnCluster.Builder.create(this, "patient-kafka")
                .clusterName("patient-kafka")
                .kafkaVersion("3.6.0")
                .numberOfBrokerNodes(1)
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
}
