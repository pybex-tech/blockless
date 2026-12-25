locals {
  # AWS offers its smallest servers only with the older ZooKeeper mode. The services can't tell the difference.
  # To change the mode later, a new Kafka has to be made
  kafka_version = startswith(var.sizes.kafka, "kafka.t3.") ? "3.9.x" : "3.9.x.kraft"
}

resource "aws_msk_configuration" "this" {
  name           = local.name
  kafka_versions = [local.kafka_version]
  # Every message is on three servers, and a write counts once two have it
  server_properties = <<-EOT
    auto.create.topics.enable=false
    default.replication.factor=3
    min.insync.replicas=2
    offsets.topic.replication.factor=3
    transaction.state.log.replication.factor=3
    transaction.state.log.min.isr=2
    unclean.leader.election.enable=false
  EOT
  lifecycle {
    create_before_destroy = true
  }
}

resource "aws_msk_cluster" "this" {
  cluster_name           = local.name
  kafka_version          = local.kafka_version
  number_of_broker_nodes = 3

  broker_node_group_info {
    instance_type   = var.sizes.kafka
    client_subnets  = module.network.private_subnets
    security_groups = [aws_security_group.data["kafka"].id]
    storage_info {
      ebs_storage_info {
        volume_size = var.sizes.kafka_gb
      }
    }
  }

  client_authentication {
    sasl {
      scram = true
    }
  }
  encryption_info {
    encryption_in_transit {
      client_broker = "TLS"
      in_cluster    = true
    }
  }
  configuration_info {
    arn      = aws_msk_configuration.this.arn
    revision = aws_msk_configuration.this.latest_revision
  }
}

# Kafka reads its password from a secret, which must have this name prefix and its own key
resource "aws_kms_key" "kafka" {
  description         = "${local.name} Kafka password"
  enable_key_rotation = true
}

resource "random_password" "kafka" {
  length  = 40
  special = false
}

resource "aws_secretsmanager_secret" "kafka" {
  name       = "AmazonMSK_${local.name}"
  kms_key_id = aws_kms_key.kafka.arn
}

resource "aws_secretsmanager_secret_version" "kafka" {
  secret_id     = aws_secretsmanager_secret.kafka.id
  secret_string = jsonencode({ username = "daily-updates", password = random_password.kafka.result })
}

resource "aws_msk_single_scram_secret_association" "this" {
  cluster_arn = aws_msk_cluster.this.arn
  secret_arn  = aws_secretsmanager_secret_version.kafka.secret_arn
}

locals {
  kafka_login = "org.apache.kafka.common.security.scram.ScramLoginModule required username=\"daily-updates\" password=\"${random_password.kafka.result}\";"
}
