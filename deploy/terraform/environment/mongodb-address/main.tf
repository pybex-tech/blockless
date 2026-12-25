# Reads the private address of the database, which Atlas publishes a little after the private line is ready.

terraform {
  required_providers {
    mongodbatlas = { source = "mongodb/mongodbatlas" }
  }
}

variable "project_id" {
  type = string
}

variable "cluster_name" {
  type = string
}

data "mongodbatlas_advanced_cluster" "this" {
  project_id = var.project_id
  name       = var.cluster_name
  lifecycle {
    postcondition {
      condition     = length(self.connection_strings.private_endpoint) > 0
      error_message = "Atlas hasn't published the private address yet. Run \"terraform apply\" again in a few minutes."
    }
  }
}

output "host" {
  value = trimprefix(data.mongodbatlas_advanced_cluster.this.connection_strings.private_endpoint[0].srv_connection_string, "mongodb+srv://")
}
