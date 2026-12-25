module "cluster" {
  source  = "terraform-aws-modules/eks/aws"
  version = "21.31.0"

  name               = local.name
  kubernetes_version = var.kubernetes_version
  # Standard support lasts about 14 months per version. Without this, AWS moves to extended support, at 6 times the price
  upgrade_policy = { support_type = "STANDARD" }

  vpc_id     = module.network.vpc_id
  subnet_ids = module.network.private_subnets

  endpoint_public_access       = true
  endpoint_public_access_cidrs = var.admin_ip_ranges
  # Whoever runs Terraform first can manage the cluster
  enable_cluster_creator_admin_permissions = true

  # Auto Mode: AWS adds and removes servers, and runs the load balancers, disks and network rules
  compute_config = {
    enabled    = true
    node_pools = ["general-purpose", "system"]
  }

  addons = {
    metrics-server = {}
    # Sends every container's log to CloudWatch
    amazon-cloudwatch-observability = {
      pod_identity_association = [{
        role_arn        = aws_iam_role.pod["logs"].arn
        service_account = "cloudwatch-agent"
      }]
      configuration_values = jsonencode({
        containerLogs = { enabled = true }
        # Prometheus already collects these, and CloudWatch charges for them
        agent = { config = { logs = { metrics_collected = { kubernetes = { enhanced_container_insights = false } } } } }
      })
    }
  }
}

resource "aws_cloudwatch_log_group" "containers" {
  for_each          = toset(["application", "dataplane", "host", "performance"])
  name              = "/aws/containerinsights/${local.name}/${each.key}"
  retention_in_days = 30
}

# What each part of the cluster may do in AWS. Pods get these roles without any stored key
locals {
  pods = {
    media        = { namespace = "daily-updates", account = "media-service" }
    secrets      = { namespace = "external-secrets", account = "external-secrets" }
    alertmanager = { namespace = "monitoring", account = "alertmanager" }
    logs         = { namespace = "amazon-cloudwatch", account = "cloudwatch-agent" }
  }
  pod_permissions = {
    media = [
      { Effect = "Allow", Action = ["s3:GetObject", "s3:PutObject", "s3:DeleteObject"], Resource = "${aws_s3_bucket.files.arn}/*" },
      { Effect = "Allow", Action = "s3:ListBucket", Resource = aws_s3_bucket.files.arn }, # without it, a missing file looks like "forbidden"
    ]
    secrets = [
      { Effect = "Allow", Action = ["secretsmanager:GetSecretValue", "secretsmanager:DescribeSecret"], Resource = [for secret in aws_secretsmanager_secret.this : secret.arn] },
    ]
    alertmanager = [
      { Effect = "Allow", Action = "sns:Publish", Resource = aws_sns_topic.alerts.arn },
    ]
  }
}

resource "aws_iam_role" "pod" {
  for_each = local.pods
  name     = "${local.name}-${each.key}"
  assume_role_policy = jsonencode({
    Version = "2012-10-17"
    Statement = [{
      Effect    = "Allow"
      Action    = ["sts:AssumeRole", "sts:TagSession"]
      Principal = { Service = "pods.eks.amazonaws.com" }
    }]
  })
}

resource "aws_iam_role_policy" "pod" {
  for_each = local.pod_permissions
  name     = each.key
  role     = aws_iam_role.pod[each.key].id
  policy   = jsonencode({ Version = "2012-10-17", Statement = each.value })
}

resource "aws_iam_role_policy_attachment" "logs" {
  role       = aws_iam_role.pod["logs"].name
  policy_arn = "arn:aws:iam::aws:policy/CloudWatchAgentServerPolicy"
}

resource "aws_eks_pod_identity_association" "pod" {
  for_each        = { for name, pod in local.pods : name => pod if name != "logs" } # the add-on makes its own
  cluster_name    = module.cluster.cluster_name
  namespace       = each.value.namespace
  service_account = each.value.account
  role_arn        = aws_iam_role.pod[each.key].arn
}
