{{- define "pikepayment.env" -}}
- name: SPRING_PROFILES_ACTIVE
  value: {{ .Values.profile | quote }}
- name: SERVER_PORT
  value: "8080"
- name: RABBITMQ_HOST
  value: {{ .Values.rabbitmq.host | quote }}
- name: RABBITMQ_PORT
  value: {{ .Values.rabbitmq.port | quote }}
- name: RABBITMQ_USER
  value: {{ .Values.rabbitmq.username | quote }}
- name: RABBITMQ_PASSWORD
  valueFrom: {secretKeyRef: {name: {{ .Values.secretName }}, key: rabbitmq-password}}
- name: OTLP_EXPORT
  value: {{ .Values.otlp.enabled | quote }}
{{- if .Values.otlp.enabled }}
- name: OTLP_ENDPOINT
  value: {{ .Values.otlp.endpoint | quote }}
{{- end }}
{{- end }}

{{- define "pikepayment.securityContext" -}}
runAsNonRoot: true
runAsUser: 10001
allowPrivilegeEscalation: false
readOnlyRootFilesystem: true
capabilities: {drop: [ALL]}
seccompProfile: {type: RuntimeDefault}
{{- end }}

{{/* What makes a rolling update invisible; see docs/adr/0013-kubernetes.md */}}
{{- define "pikepayment.lifecycle" -}}
startupProbe:
  httpGet: {path: /actuator/health/liveness, port: http}
  periodSeconds: 2
  failureThreshold: 60
readinessProbe:
  httpGet: {path: /actuator/health/readiness, port: http}
  periodSeconds: 2
livenessProbe:
  httpGet: {path: /actuator/health/liveness, port: http}
  periodSeconds: 10
lifecycle:
  preStop:
    # The pod leaves the list of endpoints and is told to stop at the same time. Wait until nobody sends to it any more.
    sleep: {seconds: 8}
{{- end }}
