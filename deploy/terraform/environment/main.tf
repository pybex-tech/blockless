# One environment (staging or production) on AWS, with its database on MongoDB Atlas.
# deploy/README.md has the steps.

terraform {
  required_version = ">= 1.17"

  backend "s3" { # the bucket and key are given to "terraform init"
    use_lockfile = true
    encrypt      = true
  }

  required_providers {
    aws          = { source = "hashicorp/aws", version = "~> 6.75" }
    random       = { source = "hashicorp/random", version = "~> 3.9" }
    mongodbatlas = { source = "mongodb/mongodbatlas", version = "~> 2.23" }
  }
}

provider "aws" {
  region = var.region
  default_tags {
    tags = { app = "daily-updates", environment = var.environment, managed-by = "terraform" }
  }
}

# Reads MONGODB_ATLAS_CLIENT_ID and MONGODB_ATLAS_CLIENT_SECRET from the environment
provider "mongodbatlas" {}

data "aws_caller_identity" "current" {}

locals {
  name       = "daily-updates-${var.environment}"
  production = var.environment == "production"
}
