output "bucket" {
  value = aws_s3_bucket.run.id
}

output "zone" {
  value = local.zone
}

output "instances" {
  value = { for name, instance in aws_instance.machine : name => instance.id }
}
