# Made once, for all environments: where images are kept, and GitHub's permission to put them there.

terraform {
  required_version = ">= 1.17"

  backend "s3" {
    key          = "shared.tfstate"
    use_lockfile = true
    encrypt      = true
  }

  required_providers {
    aws = { source = "hashicorp/aws", version = "~> 6.75" }
  }
}

provider "aws" {
  region = var.region
  default_tags {
    tags = { app = "daily-updates", managed-by = "terraform" }
  }
}

variable "region" {
  type    = string
  default = "ap-south-1"
}

variable "github_repository" {
  type        = string
  description = "For example my-company/daily-updates-backend"
  validation {
    condition     = can(regex("^[A-Za-z0-9-]+/[A-Za-z0-9._-]+$", var.github_repository))
    error_message = "Write it as owner/name."
  }
}

resource "aws_ecr_repository" "image" {
  for_each = toset([
    "api-gateway", "identity-service", "people-service", "work-service", "updates-service", "media-service",
    "notification-service", "dashboard-service", "location-service", "calendar-service", "outbox-connect"
  ])
  name                 = "daily-updates/${each.key}"
  image_tag_mutability = "IMMUTABLE" # a tag is a commit, so it must always mean the same image
  image_scanning_configuration {
    scan_on_push = true
  }
}

resource "aws_ecr_lifecycle_policy" "image" {
  for_each   = aws_ecr_repository.image
  repository = each.value.name
  policy = jsonencode({
    rules = [{
      rulePriority = 1
      description  = "Keep the last 100 images, enough to go back several months"
      selection    = { tagStatus = "any", countType = "imageCountMoreThan", countNumber = 100 }
      action       = { type = "expire" }
    }]
  })
}

# GitHub Actions signs in with a short-lived token, so there is no AWS password to store in GitHub
resource "aws_iam_openid_connect_provider" "github" {
  url            = "https://token.actions.githubusercontent.com"
  client_id_list = ["sts.amazonaws.com"]
}

resource "aws_iam_role" "github" {
  name = "daily-updates-github-images"
  assume_role_policy = jsonencode({
    Version = "2012-10-17"
    Statement = [{
      Effect    = "Allow"
      Action    = "sts:AssumeRoleWithWebIdentity"
      Principal = { Federated = aws_iam_openid_connect_provider.github.arn }
      Condition = {
        StringEquals = {
          "token.actions.githubusercontent.com:aud" = "sts.amazonaws.com"
          # Only the main branch, so a pull request can't publish images
          "token.actions.githubusercontent.com:sub" = "repo:${var.github_repository}:ref:refs/heads/main"
        }
      }
    }]
  })
}

resource "aws_iam_role_policy" "github" {
  name = "push-images"
  role = aws_iam_role.github.id
  policy = jsonencode({
    Version = "2012-10-17"
    Statement = [
      { Effect = "Allow", Action = "ecr:GetAuthorizationToken", Resource = "*" },
      {
        Effect = "Allow"
        Action = [
          "ecr:BatchCheckLayerAvailability", "ecr:BatchGetImage", "ecr:GetDownloadUrlForLayer", "ecr:DescribeImages",
          "ecr:InitiateLayerUpload", "ecr:UploadLayerPart", "ecr:CompleteLayerUpload", "ecr:PutImage"
        ]
        Resource = [for repository in aws_ecr_repository.image : repository.arn]
      }
    ]
  })
}

output "github_settings" {
  description = "Add these in GitHub under Settings > Secrets and variables > Actions > Variables"
  value = {
    AWS_REGION   = var.region
    AWS_ROLE     = aws_iam_role.github.arn
    ECR_REGISTRY = split("/", aws_ecr_repository.image["api-gateway"].repository_url)[0]
  }
}
