# One secret per service, named daily-updates/<environment>/<service>. The External Secrets Operator copies them into the
# cluster, where each service sees only its own. The names of the values are listed in the README, under
# "Settings for a real environment".

# These protect phone numbers and sign-ins. If the "encryption" ones are lost, saved phone numbers can't be read again
resource "random_bytes" "key" {
  for_each = toset(["identity-encryption", "identity-hash", "people-encryption", "people-hash", "updates-service", "notification-service", "calendar-service"])
  length   = 32
  lifecycle {
    prevent_destroy = true
  }
}

locals {
  secrets_prefix = "daily-updates/${var.environment}"
  key            = { for name, key in random_bytes.key : name => key.base64 }

  redis_settings = {
    REDIS_HOST                 = aws_elasticache_replication_group.this.primary_endpoint_address
    SPRING_DATA_REDIS_PASSWORD = random_password.redis.result
  }
  # Same for every service that has a database
  data_settings = {
    for name in local.databases : "${name}-service" => {
      MONGODB_URI                              = local.mongodb_uri["${name}-service"]
      KAFKA_SERVERS                            = aws_msk_cluster.this.bootstrap_brokers_sasl_scram
      SPRING_KAFKA_PROPERTIES_SASL_JAAS_CONFIG = local.kafka_login
    }
  }

  secrets = merge(local.data_settings, {
    api-gateway = local.redis_settings
    identity-service = merge(local.data_settings["identity-service"], local.redis_settings, {
      IDENTITY_ENCRYPTION_KEY     = local.key["identity-encryption"]
      IDENTITY_HASH_KEY           = local.key["identity-hash"]
      UPDATES_SERVICE_SECRET      = local.key["updates-service"]
      NOTIFICATION_SERVICE_SECRET = local.key["notification-service"]
      CALENDAR_SERVICE_SECRET     = local.key["calendar-service"]
    })
    people-service = merge(local.data_settings["people-service"], {
      PEOPLE_ENCRYPTION_KEY = local.key["people-encryption"]
      PEOPLE_HASH_KEY       = local.key["people-hash"]
    })
    updates-service      = merge(local.data_settings["updates-service"], { UPDATES_SERVICE_SECRET = local.key["updates-service"] })
    notification-service = merge(local.data_settings["notification-service"], { NOTIFICATION_SERVICE_SECRET = local.key["notification-service"] })
    calendar-service     = merge(local.data_settings["calendar-service"], { CALENDAR_SERVICE_SECRET = local.key["calendar-service"] })
    media-service        = merge(local.data_settings["media-service"], { S3_BUCKET = aws_s3_bucket.files.bucket, AWS_REGION = var.region })
    location-service     = merge(local.data_settings["location-service"], local.redis_settings)
    outbox-connect = {
      OUTBOX_MONGODB_URI = local.mongodb_uri["outbox-connect"]
      KAFKA_SERVERS      = aws_msk_cluster.this.bootstrap_brokers_sasl_scram
      KAFKA_LOGIN        = local.kafka_login
    }
  })
}

resource "aws_secretsmanager_secret" "this" {
  for_each = toset(concat([for name in local.databases : "${name}-service"], ["api-gateway", "outbox-connect", "outside-services"]))
  name     = "${local.secrets_prefix}/${each.key}"
}

resource "aws_secretsmanager_secret_version" "service" {
  for_each      = toset([for name in keys(aws_secretsmanager_secret.this) : name if name != "outside-services"])
  secret_id     = aws_secretsmanager_secret.this[each.key].id
  secret_string = jsonencode(local.secrets[each.key])
}

# Filled in by hand, in the AWS console. Terraform only makes the empty form and never changes it again
resource "aws_secretsmanager_secret_version" "outside_services" {
  secret_id = aws_secretsmanager_secret.this["outside-services"].id
  secret_string = jsonencode({
    for name in [
      "MSG91_AUTH_KEY", "MSG91_CODE_TEMPLATE_ID", "MSG91_INVITE_TEMPLATE_ID", "FIREBASE_PROJECT_ID", "FIREBASE_CREDENTIALS_JSON",
      "GOOGLE_MAPS_API_KEY", "MICROSOFT_CLIENT_ID", "MICROSOFT_CLIENT_SECRET", "MICROSOFT_TEAMS_APP_ID",
      "FIRST_ORGANISATION_NAME", "FIRST_ADMIN_NAME", "FIRST_ADMIN_PHONE"
    ] : name => ""
  })
  lifecycle {
    ignore_changes = [secret_string]
  }
}
