variable "profile" {
  description = "AWS CLI profile; null uses the standard environment variables (loadtest.sh loads them from .env)."
  type        = string
  default     = null
}

variable "region" {
  type    = string
  default = "us-east-1"
}

variable "zone" {
  description = "Availability zone; empty takes the first zone that offers every instance type."
  type        = string
  default     = ""
}

variable "run_id" {
  description = "Identifies this run in tags and in the results directory."
  type        = string
}

variable "cells" {
  description = "The variants of this batch, each with its index among all variants (which fixes its private addresses)."
  type        = map(number)
}

variable "bundles_dir" {
  description = "Directory of the application bundles (gradlew :loadtest:bundles writes loadtest/build/bundles)."
  type        = string
}

variable "placement_strategy" {
  description = "cluster: every machine in one cluster placement group; none: no placement group (loadtest.sh falls back to it when the cluster has no capacity). A spread group would hold at most 7 machines per zone."
  type        = string
  default     = "cluster"
  validation {
    condition     = contains(["cluster", "none"], var.placement_strategy)
    error_message = "placement_strategy is cluster or none."
  }
}

variable "server_type" {
  description = "The service under test: 4 Graviton3 cores, as the JMH machines."
  type        = string
  default     = "c7g.xlarge"
}

variable "load_type" {
  description = "The load generator (k6): twice the server's cores, so that it is not the bottleneck."
  type        = string
  default     = "c7g.2xlarge"
}

variable "stub_type" {
  description = "The downstream stub."
  type        = string
  default     = "c7g.xlarge"
}

variable "jvm_flags" {
  description = "JVM flags of every service and of the stub (the server adds the flight recording)."
  type        = string
  default     = "-Xms2g -Xmx2g -XX:+UseG1GC -XX:+AlwaysPreTouch"
}

variable "k6_version" {
  description = "The k6 release the load machine downloads from GitHub (checksum verified)."
  type        = string
  default     = "v2.4.0"
}

variable "rate" {
  description = "Requests per second of the fixed stages."
  type        = number
}

variable "ramp" {
  description = "Comma-separated rates of the ramp's steps."
  type        = string
}

variable "scale" {
  description = "Multiplies every stage duration (1: 10 minutes)."
  type        = number
  default     = 1
}

variable "rates" {
  description = "Rates of the fixed stage per framework (the variant's first word) and phase, e.g. { java = \"local:20000,zero:12000\" }; a phase or framework not listed uses rate."
  type        = map(string)
  default     = {}
}

variable "phases" {
  description = "Empty: one run of the full scenario. Otherwise comma-separated phases run one after the other in each cell, each with a fresh service and the short profile of loadtest.js: local (no downstream call) or zero (the stub with no added latency)."
  type        = string
  default     = ""
}

variable "max_minutes" {
  description = "Hard limit: a machine powers off (and terminates) after this many minutes whatever happens."
  type        = number
  default     = 45
}
