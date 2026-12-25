locals {
  databases     = toset(["identity", "people", "work", "updates", "media", "notification", "dashboard", "location", "calendar"])
  outboxes      = toset(["identity", "people", "work", "updates", "calendar"])
  atlas_region  = upper(replace(var.region, "-", "_"))
  mongodb_users = setunion([for name in local.databases : "${name}-service"], ["outbox-connect"])
}

resource "mongodbatlas_project" "this" {
  name   = local.name
  org_id = var.atlas_organisation_id
}

resource "mongodbatlas_advanced_cluster" "this" {
  project_id   = mongodbatlas_project.this.id
  name         = local.name
  cluster_type = "REPLICASET"
  # Debezium 3.8 is tested up to 8.0
  mongo_db_major_version = "8.0"

  backup_enabled                 = true
  pit_enabled                    = local.production # can go back to any minute
  termination_protection_enabled = local.production

  replication_specs = [{
    region_configs = [{
      provider_name   = "AWS"
      region_name     = local.atlas_region
      priority        = 7
      electable_specs = { instance_size = var.sizes.mongodb, node_count = 3 } # one per zone
      auto_scaling    = { disk_gb_enabled = true }
    }]
  }]

  advanced_configuration = {
    minimum_enabled_tls_protocol = "TLS1_2"
    # How long events can wait if Debezium is down
    oplog_min_retention_hours = 72
  }

  lifecycle {
    prevent_destroy = true
  }
}

# A private line between our network and the database. Nothing is reachable from the internet
resource "mongodbatlas_privatelink_endpoint" "this" {
  project_id    = mongodbatlas_project.this.id
  provider_name = "AWS"
  region        = local.atlas_region
}

resource "aws_security_group" "mongodb" {
  name        = "${local.name}-mongodb"
  description = "mongodb, from the cluster only"
  vpc_id      = module.network.vpc_id
}

resource "aws_vpc_security_group_ingress_rule" "mongodb" {
  security_group_id            = aws_security_group.mongodb.id
  referenced_security_group_id = module.cluster.cluster_primary_security_group_id
  ip_protocol                  = "tcp"
  from_port                    = 1024 # Atlas gives each database server its own port
  to_port                      = 65535
}

resource "aws_vpc_endpoint" "mongodb" {
  vpc_id             = module.network.vpc_id
  service_name       = mongodbatlas_privatelink_endpoint.this.endpoint_service_name
  vpc_endpoint_type  = "Interface"
  subnet_ids         = module.network.private_subnets
  security_group_ids = [aws_security_group.mongodb.id]
}

resource "mongodbatlas_privatelink_endpoint_service" "this" {
  project_id          = mongodbatlas_project.this.id
  private_link_id     = mongodbatlas_privatelink_endpoint.this.private_link_id
  endpoint_service_id = aws_vpc_endpoint.mongodb.id
  provider_name       = "AWS"
}

module "mongodb_address" {
  source       = "./mongodb-address"
  project_id   = mongodbatlas_project.this.id
  cluster_name = mongodbatlas_advanced_cluster.this.name
  depends_on   = [mongodbatlas_privatelink_endpoint_service.this]
}

resource "random_password" "mongodb" {
  for_each = local.mongodb_users
  length   = 40
  special  = false
}

# Each service can use only its own database
resource "mongodbatlas_database_user" "service" {
  for_each           = local.databases
  project_id         = mongodbatlas_project.this.id
  auth_database_name = "admin"
  username           = "${each.key}-service"
  password           = random_password.mongodb["${each.key}-service"].result
  roles {
    role_name     = "readWrite"
    database_name = each.key
  }
  roles {
    role_name     = "dbAdmin" # services set up their own collections and rules when they start
    database_name = each.key
  }
  scopes {
    name = mongodbatlas_advanced_cluster.this.name
    type = "CLUSTER"
  }
}

# Debezium can read the outboxes and nothing else
resource "mongodbatlas_database_user" "outbox" {
  project_id         = mongodbatlas_project.this.id
  auth_database_name = "admin"
  username           = "outbox-connect"
  password           = random_password.mongodb["outbox-connect"].result
  dynamic "roles" {
    for_each = local.outboxes
    content {
      role_name       = "read"
      database_name   = roles.value
      collection_name = "outbox"
    }
  }
  scopes {
    name = mongodbatlas_advanced_cluster.this.name
    type = "CLUSTER"
  }
}

locals {
  mongodb_uri = {
    for user in local.mongodb_users : user =>
    "mongodb+srv://${user}:${random_password.mongodb[user].result}@${module.mongodb_address.host}/${trimsuffix(user, "-service") == user ? "" : trimsuffix(user, "-service")}?authSource=admin&retryWrites=true&w=majority"
  }
}
