data "aws_availability_zones" "available" {
  state = "available"
  filter {
    name   = "opt-in-status"
    values = ["opt-in-not-required"]
  }
}

module "network" {
  source  = "terraform-aws-modules/vpc/aws"
  version = "6.9.0"

  name = local.name
  cidr = var.network_range
  azs  = slice(data.aws_availability_zones.available.names, 0, 3)

  private_subnets = [for i in range(3) : cidrsubnet(var.network_range, 4, i)]
  public_subnets  = [for i in range(3) : cidrsubnet(var.network_range, 8, 240 + i)]

  # The way out to the internet. Production has one per zone, so losing a zone doesn't cut off the others
  enable_nat_gateway     = true
  single_nat_gateway     = !local.production
  one_nat_gateway_per_az = local.production

  public_subnet_tags  = { "kubernetes.io/role/elb" = 1 }
  private_subnet_tags = { "kubernetes.io/role/internal-elb" = 1 }
}

# Files go to S3 directly instead of through the paid way out
resource "aws_vpc_endpoint" "s3" {
  vpc_id          = module.network.vpc_id
  service_name    = "com.amazonaws.${var.region}.s3"
  route_table_ids = module.network.private_route_table_ids
}

# Kafka, Redis and MongoDB accept connections only from the cluster
resource "aws_security_group" "data" {
  for_each    = { kafka = 9096, redis = 6379 }
  name        = "${local.name}-${each.key}"
  description = "${each.key}, from the cluster only"
  vpc_id      = module.network.vpc_id
}

resource "aws_vpc_security_group_ingress_rule" "data" {
  for_each                     = { kafka = 9096, redis = 6379 }
  security_group_id            = aws_security_group.data[each.key].id
  referenced_security_group_id = module.cluster.cluster_primary_security_group_id
  ip_protocol                  = "tcp"
  from_port                    = each.value
  to_port                      = each.value
}
