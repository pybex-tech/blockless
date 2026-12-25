variable "environment" {
  type = string
  validation {
    condition     = contains(["staging", "production"], var.environment)
    error_message = "Use staging or production."
  }
}

variable "api_host" {
  type        = string
  description = "The address the app calls, for example api.example.com"
}

variable "web_origins" {
  type        = list(string)
  description = "Where the web app runs, for example [\"https://app.example.com\"]. Browsers on these pages may send files to storage"
  default     = []
  validation {
    condition     = alltrue([for origin in var.web_origins : can(regex("^https://[a-z0-9.-]+$", origin))])
    error_message = "Write each one as https:// and the host, without a slash at the end."
  }
}

variable "alert_email" {
  type        = string
  description = "Who gets the alerts. AWS sends this address a link to confirm"
}

variable "admin_ip_ranges" {
  type        = list(string)
  description = "Where the cluster may be managed from, for example [\"203.0.113.7/32\"] for one office address"
  validation {
    condition     = length(var.admin_ip_ranges) > 0 && !contains(var.admin_ip_ranges, "0.0.0.0/0")
    error_message = "List your own addresses, not the whole internet."
  }
}

variable "atlas_organisation_id" {
  type        = string
  description = "In MongoDB Atlas, under Organization Settings"
}

variable "region" {
  type    = string
  default = "ap-south-1" # Mumbai
}

variable "network_range" {
  type    = string
  default = "10.20.0.0/16"
}

variable "kubernetes_version" {
  type    = string
  default = "1.36"
}

variable "sizes" {
  description = "How big the databases are. Each can be changed later without losing data"
  type = object({
    mongodb  = string
    kafka    = string
    kafka_gb = number
    redis    = string
  })
}
