environment = "staging"
api_host    = "api-staging.example.com"           # yours
alert_email = "alerts@example.com"                # yours
web_origins = ["https://app-staging.example.com"] # yours

admin_ip_ranges       = ["203.0.113.7/32"] # yours
atlas_organisation_id = ""                 # yours

sizes = {
  mongodb  = "M10"
  kafka    = "kafka.t3.small"
  kafka_gb = 20
  redis    = "cache.t4g.micro"
}
