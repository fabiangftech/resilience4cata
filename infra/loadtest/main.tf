# Temporary EC2 machines for the HTTP load test, separate from the JMH machines in infra/ (own state, own names).
# One cell per variant: a server (the service under test), a load generator (k6) and a downstream stub, all of the
# same instance types, in one subnet of one zone and, if capacity allows, one cluster placement group. Each machine
# does its part, uploads its results to S3 and terminates itself. Driven by infra/loadtest.sh, which applies one
# batch of cells at a time when the vCPU quota cannot hold them all; see docs/en/benchmarks.md#http-load-test.

terraform {
  required_version = ">= 1.5"
  required_providers {
    aws = {
      source  = "hashicorp/aws"
      version = "~> 5.0"
    }
  }
}

provider "aws" {
  region  = var.region
  profile = var.profile
  default_tags {
    tags = {
      Project = "resilience4cata-loadtest"
      Run     = var.run_id
    }
  }
}

locals {
  roles = {
    stub   = { type = var.stub_type, host = 1 }
    server = { type = var.server_type, host = 2 }
    load   = { type = var.load_type, host = 3 }
  }
  # Every machine of this batch: "<variant>-<role>". Private addresses come from the variant's index among all
  # variants, so a machine of the next batch never takes the address of one still terminating.
  machines = merge([
    for variant, index in var.cells : {
      for role, r in local.roles : "${variant}-${role}" => {
        variant = variant
        role    = role
        type    = r.type
        ip      = cidrhost(aws_subnet.run.cidr_block, 10 + index * 4 + r.host)
        stub    = cidrhost(aws_subnet.run.cidr_block, 10 + index * 4 + 1)
        server  = cidrhost(aws_subnet.run.cidr_block, 10 + index * 4 + 2)
        rates   = lookup(var.rates, split("-", variant)[0], "")
      }
    }
  ]...)
}

# Latest Amazon Linux 2023 for Graviton.
data "aws_ssm_parameter" "ami" {
  name = "/aws/service/ami-amazon-linux-latest/al2023-ami-kernel-default-arm64"
}

# The zones that offer every instance type: a cluster placement group lives in one zone.
data "aws_ec2_instance_type_offerings" "zones" {
  for_each      = toset([var.server_type, var.load_type, var.stub_type])
  location_type = "availability-zone"
  filter {
    name   = "instance-type"
    values = [each.value]
  }
}

locals {
  zone = var.zone != "" ? var.zone : sort(setintersection([for o in data.aws_ec2_instance_type_offerings.zones : o.locations]...))[0]
}

# A throwaway network for this run: one public subnet; the machines of a cell reach each other on their private
# addresses, and nothing from outside reaches them.
resource "aws_vpc" "run" {
  cidr_block = "10.44.0.0/16"
}

resource "aws_internet_gateway" "run" {
  vpc_id = aws_vpc.run.id
}

resource "aws_route_table" "run" {
  vpc_id = aws_vpc.run.id
  route {
    cidr_block = "0.0.0.0/0"
    gateway_id = aws_internet_gateway.run.id
  }
}

resource "aws_subnet" "run" {
  vpc_id                  = aws_vpc.run.id
  availability_zone       = local.zone
  cidr_block              = "10.44.1.0/24"
  map_public_ip_on_launch = true
}

resource "aws_route_table_association" "run" {
  subnet_id      = aws_subnet.run.id
  route_table_id = aws_route_table.run.id
}

resource "aws_placement_group" "run" {
  count    = var.placement_strategy == "cluster" ? 1 : 0
  name     = "r4c-loadtest-${var.run_id}"
  strategy = "cluster"
}

resource "aws_s3_bucket" "run" {
  bucket_prefix = "r4c-loadtest-"
  force_destroy = true
}

resource "aws_s3_bucket_public_access_block" "run" {
  bucket                  = aws_s3_bucket.run.id
  block_public_acls       = true
  block_public_policy     = true
  ignore_public_acls      = true
  restrict_public_buckets = true
}

# The application bundles (gradlew :loadtest:bundles), the k6 script and the CPU sampler.
resource "aws_s3_object" "bundle" {
  for_each = fileset(var.bundles_dir, "*.tar.gz")
  bucket   = aws_s3_bucket.run.id
  key      = "src/${each.value}"
  source   = "${var.bundles_dir}/${each.value}"
  etag     = filemd5("${var.bundles_dir}/${each.value}")
}

resource "aws_s3_object" "tool" {
  for_each = toset(["loadtest.js", "cpu-sampler.sh"])
  bucket   = aws_s3_bucket.run.id
  key      = "src/${each.value}"
  source   = "${path.module}/${each.value}"
  etag     = filemd5("${path.module}/${each.value}")
}

resource "aws_iam_role" "machine" {
  name_prefix = "r4c-loadtest-"
  assume_role_policy = jsonencode({
    Version = "2012-10-17"
    Statement = [{
      Effect    = "Allow"
      Principal = { Service = "ec2.amazonaws.com" }
      Action    = "sts:AssumeRole"
    }]
  })
}

# The machines may only read the sources and the done markers, and write results, in this run's bucket.
resource "aws_iam_role_policy" "machine" {
  role = aws_iam_role.machine.id
  policy = jsonencode({
    Version = "2012-10-17"
    Statement = [
      {
        Effect   = "Allow"
        Action   = ["s3:GetObject"]
        Resource = ["${aws_s3_bucket.run.arn}/src/*", "${aws_s3_bucket.run.arn}/results/*"]
      },
      {
        Effect   = "Allow"
        Action   = ["s3:PutObject"]
        Resource = "${aws_s3_bucket.run.arn}/results/*"
      }
    ]
  })
}

resource "aws_iam_instance_profile" "machine" {
  name_prefix = "r4c-loadtest-"
  role        = aws_iam_role.machine.name
}

# Traffic only between the machines of the run; no inbound access from outside.
resource "aws_security_group" "machine" {
  name_prefix = "r4c-loadtest-"
  vpc_id      = aws_vpc.run.id
  ingress {
    from_port = 0
    to_port   = 0
    protocol  = "-1"
    self      = true
  }
  egress {
    from_port   = 0
    to_port     = 0
    protocol    = "-1"
    cidr_blocks = ["0.0.0.0/0"]
  }
}

resource "aws_instance" "machine" {
  for_each = local.machines

  ami                         = data.aws_ssm_parameter.ami.value
  instance_type               = each.value.type
  subnet_id                   = aws_subnet.run.id
  private_ip                  = each.value.ip
  placement_group             = var.placement_strategy == "cluster" ? aws_placement_group.run[0].id : null
  vpc_security_group_ids      = [aws_security_group.machine.id]
  iam_instance_profile        = aws_iam_instance_profile.machine.name
  associate_public_ip_address = true
  # Powering off terminates the machine (on-demand only: no spot here, so every cell gets the same capacity).
  instance_initiated_shutdown_behavior = "terminate"

  metadata_options {
    http_tokens = "required"
  }

  root_block_device {
    volume_size = 20
    volume_type = "gp3"
  }

  user_data = templatefile("${path.module}/user-data.sh.tftpl", {
    bucket      = aws_s3_bucket.run.id
    variant     = each.value.variant
    role        = each.value.role
    stub_ip     = each.value.stub
    server_ip   = each.value.server
    max_minutes = var.max_minutes
    jvm_flags   = var.jvm_flags
    k6_version  = var.k6_version
    rate        = var.rate
    ramp        = var.ramp
    scale       = var.scale
    phases      = var.phases
    rates       = each.value.rates
  })

  tags = {
    Name    = "r4c-loadtest-${each.key}"
    Variant = each.value.variant
    Role    = each.value.role
  }

  depends_on = [aws_s3_object.bundle, aws_s3_object.tool, aws_iam_role_policy.machine, aws_route_table_association.run]
}
