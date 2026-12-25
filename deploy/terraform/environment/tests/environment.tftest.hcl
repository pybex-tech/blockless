# Checks the plan without an AWS or Atlas account. Run with: terraform test
mock_provider "random" {
  mock_resource "random_password" {
    defaults = { result = "0123456789abcdefghijABCDEFGHIJ0123456789" }
  }
}
mock_provider "aws" {
  mock_data "aws_availability_zones" {
    defaults = { names = ["ap-south-1a", "ap-south-1b", "ap-south-1c"] }
  }
  mock_data "aws_caller_identity" {
    defaults = { account_id = "123456789012", arn = "arn:aws:iam::123456789012:user/test" }
  }
  mock_data "aws_iam_policy_document" {
    defaults = { json = "{\"Version\":\"2012-10-17\",\"Statement\":[]}" }
  }
  mock_data "aws_iam_session_context" {
    defaults = { issuer_arn = "arn:aws:iam::123456789012:user/test" }
  }
  mock_data "aws_partition" {
    defaults = { partition = "aws", dns_suffix = "amazonaws.com" }
  }
  mock_resource "aws_iam_role" {
    defaults = { arn = "arn:aws:iam::123456789012:role/test" }
  }
  mock_resource "aws_iam_policy" {
    defaults = { arn = "arn:aws:iam::123456789012:policy/test" }
  }
  mock_resource "aws_kms_key" {
    defaults = { arn = "arn:aws:kms:ap-south-1:123456789012:key/test" }
  }
  mock_resource "aws_msk_cluster" {
    defaults = { arn = "arn:aws:kafka:ap-south-1:123456789012:cluster/test/1", bootstrap_brokers_sasl_scram = "b-1.test:9096,b-2.test:9096" }
  }
  mock_resource "aws_msk_configuration" {
    defaults = { arn = "arn:aws:kafka:ap-south-1:123456789012:configuration/test/1", latest_revision = 1 }
  }
  mock_resource "aws_secretsmanager_secret" {
    defaults = { arn = "arn:aws:secretsmanager:ap-south-1:123456789012:secret:test" }
  }
  mock_resource "aws_secretsmanager_secret_version" {
    defaults = { secret_arn = "arn:aws:secretsmanager:ap-south-1:123456789012:secret:test" }
  }
  mock_resource "aws_sns_topic" {
    defaults = { arn = "arn:aws:sns:ap-south-1:123456789012:test" }
  }
  mock_resource "aws_s3_bucket" {
    defaults = { arn = "arn:aws:s3:::test" }
  }
  mock_resource "aws_acm_certificate" {
    defaults = { arn = "arn:aws:acm:ap-south-1:123456789012:certificate/test" }
  }
}
mock_provider "mongodbatlas" {}

# These read back what AWS and Atlas made, which pretend providers can't answer
override_module {
  target  = module.cluster
  outputs = { cluster_name = "daily-updates-test", cluster_primary_security_group_id = "sg-123" }
}
override_module {
  target  = module.mongodb_address
  outputs = { host = "test-pl-0.abc.mongodb.net" }
}

variables {
  api_host              = "api.example.com"
  alert_email           = "alerts@example.com"
  admin_ip_ranges       = ["203.0.113.7/32"]
  atlas_organisation_id = "0123456789abcdef01234567"
  sizes                 = { mongodb = "M10", kafka = "kafka.t3.small", kafka_gb = 20, redis = "cache.t4g.micro" }
}

run "staging" {
  variables {
    environment = "staging"
  }
  assert {
    condition     = aws_msk_cluster.this.kafka_version == "3.9.x"
    error_message = "AWS refuses its smallest Kafka servers in KRaft mode"
  }
  assert {
    condition     = local.secrets["identity-service"].MONGODB_URI == "mongodb+srv://identity-service:${random_password.mongodb["identity-service"].result}@test-pl-0.abc.mongodb.net/identity?authSource=admin&retryWrites=true&w=majority"
    error_message = "Each service needs its own user and database"
  }
  assert {
    condition     = strcontains(local.secrets["outbox-connect"].OUTBOX_MONGODB_URI, "mongodb.net/?authSource=admin")
    error_message = "Debezium reads several databases, so its address names none"
  }
  assert {
    condition = alltrue([for secret in ["updates-service", "notification-service", "calendar-service"] :
      local.secrets["identity-service"][upper(replace("${secret}-secret", "-", "_"))] == local.secrets[secret][upper(replace("${secret}-secret", "-", "_"))]
    ])
    error_message = "Services must share the same secret with identity-service"
  }
  assert {
    condition     = toset(keys(local.secrets)) == toset(keys(aws_secretsmanager_secret_version.service))
    error_message = "Every service needs its secret"
  }
  assert {
    condition     = output.platform.aws.registry == "123456789012.dkr.ecr.ap-south-1.amazonaws.com/daily-updates"
    error_message = "Wrong image registry"
  }
}

run "production" {
  command = plan
  variables {
    environment = "production"
    sizes       = { mongodb = "M30", kafka = "kafka.m7g.large", kafka_gb = 100, redis = "cache.t4g.small" }
  }
  assert {
    condition     = aws_msk_cluster.this.kafka_version == "3.9.x.kraft"
    error_message = "Production uses KRaft, which newer Kafka versions need"
  }
  assert {
    condition     = aws_elasticache_replication_group.this.automatic_failover_enabled && aws_elasticache_replication_group.this.num_cache_clusters == 2
    error_message = "Production needs a second Redis"
  }
  assert {
    condition     = mongodbatlas_advanced_cluster.this.termination_protection_enabled && mongodbatlas_advanced_cluster.this.pit_enabled
    error_message = "Production data must be protected"
  }
}

run "refuses_the_whole_internet" {
  command = plan
  variables {
    environment     = "staging"
    admin_ip_ranges = ["0.0.0.0/0"]
  }
  expect_failures = [var.admin_ip_ranges]
}
