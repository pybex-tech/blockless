environment = "production"
api_host    = "api.example.com"           # yours
alert_email = "alerts@example.com"        # yours
web_origins = ["https://app.example.com"] # yours

admin_ip_ranges       = ["203.0.113.7/32"] # yours
atlas_organisation_id = ""                 # yours
network_range         = "10.30.0.0/16"

sizes = {
  mongodb  = "M30"
  kafka    = "kafka.m7g.large"
  kafka_gb = 100
  redis    = "cache.t4g.small"
}
