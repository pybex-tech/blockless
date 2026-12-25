{{- define "labels" -}}
app.kubernetes.io/name: {{ .name }}
app.kubernetes.io/part-of: daily-updates
app.kubernetes.io/managed-by: {{ .root.Release.Service }}
{{- end }}

{{/* people-service -> PEOPLE_URL */}}
{{- define "urlVariable" -}}
{{ . | trimSuffix "-service" | replace "-" "_" | upper }}_URL
{{- end }}

{{- define "containerSecurity" -}}
allowPrivilegeEscalation: false
readOnlyRootFilesystem: true
capabilities: {drop: [ALL]}
{{- end }}

{{/* The JSON list of everything a service calls, with identity-service added */}}
{{- define "callsOf" -}}
{{- $calls := .service.calls | default list }}
{{- if ne .name "identity-service" }}{{ $calls = append $calls "identity-service" }}{{ end }}
{{- $calls | uniq | toJson }}
{{- end }}

{{/* The names of the services allowed to call a target, as a JSON list */}}
{{- define "callersOf" -}}
{{- $target := .target }}
{{- $callers := list }}
{{- range $name, $service := .root.Values.services }}
{{- if has $target (include "callsOf" (dict "name" $name "service" $service) | fromJsonArray) }}{{ $callers = append $callers $name }}{{ end }}
{{- end }}
{{- $callers | toJson }}
{{- end }}

{{- define "image" -}}
{{ required "image.registry is needed" .root.Values.image.registry }}/{{ .name }}:{{ required "image.tag is needed" .root.Values.image.tag }}
{{- end }}
