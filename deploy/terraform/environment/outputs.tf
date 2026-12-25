resource "aws_acm_certificate" "api" {
  domain_name       = var.api_host
  validation_method = "DNS"
  lifecycle {
    create_before_destroy = true
  }
}

resource "aws_sns_topic" "alerts" {
  name = "${local.name}-alerts"
}

resource "aws_sns_topic_subscription" "alerts" {
  topic_arn = aws_sns_topic.alerts.arn
  protocol  = "email"
  endpoint  = var.alert_email
}

output "certificate_dns_record" {
  description = "Add this at your domain provider, so that AWS can see the domain is yours"
  value       = { for option in aws_acm_certificate.api.domain_validation_options : option.domain_name => "${option.resource_record_name} CNAME ${option.resource_record_value}" }
}

# deploy/bootstrap.sh hands these to the cluster, so nobody has to copy them
output "platform" {
  value = {
    environment = var.environment
    cluster     = module.cluster.cluster_name
    apiHost     = var.api_host
    aws = {
      region         = var.region
      registry       = "${data.aws_caller_identity.current.account_id}.dkr.ecr.${var.region}.amazonaws.com/daily-updates"
      certificateArn = aws_acm_certificate.api.arn
      alertTopicArn  = aws_sns_topic.alerts.arn
      secretsPrefix  = local.secrets_prefix
    }
  }
}
