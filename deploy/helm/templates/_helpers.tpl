{{- define "astra.selectorLabels" -}}
app.kubernetes.io/name: {{ .Chart.Name }}
app.kubernetes.io/instance: {{ .Release.Name }}
{{- end }}

{{- define "astra.labels" -}}
{{ include "astra.selectorLabels" . }}
app.kubernetes.io/managed-by: {{ .Release.Service }}
{{- end }}

{{- define "astra.workspaceClaim" -}}
{{- default (printf "%s-workspace" .Release.Name) .Values.workspace.persistence.existingClaim -}}
{{- end -}}

{{- define "astra.workspaceEnv" -}}
{{- with .Values.workspace -}}
{{- if le (int64 .maxRequestBytes) (int64 .maxUploadBytes) -}}
  {{- fail "workspace.maxRequestBytes 必须大于 maxUploadBytes，为 multipart 留出空间" -}}
{{- end -}}
{{- if gt (int64 .maxWriteBytes) (int64 .maxUploadBytes) -}}
  {{- fail "workspace.maxWriteBytes 不能超过可预览和下载的 maxUploadBytes" -}}
{{- end -}}
{{- if gt (int64 .maxUploadBytes) (int64 .userQuotaBytes) -}}
  {{- fail "workspace.userQuotaBytes 不能小于 maxUploadBytes" -}}
{{- end -}}
- name: ASTRA_WORKSPACE_ROOT
  value: /mnt/sfs/astra-workspace
- name: ASTRA_WORKSPACE_MAX_UPLOAD
  value: {{ printf "%dB" (int64 .maxUploadBytes) | quote }}
- name: ASTRA_WORKSPACE_MAX_REQUEST
  value: {{ printf "%dB" (int64 .maxRequestBytes) | quote }}
- name: ASTRA_WORKSPACE_MAX_UPLOAD_BYTES
  value: {{ int64 .maxUploadBytes | quote }}
- name: ASTRA_WORKSPACE_MAX_WRITE_BYTES
  value: {{ int64 .maxWriteBytes | quote }}
- name: ASTRA_WORKSPACE_USER_QUOTA_BYTES
  value: {{ int64 .userQuotaBytes | quote }}
- name: ASTRA_WORKSPACE_TRASH_RETENTION_DAYS
  value: {{ int64 .trashRetentionDays | quote }}
{{- end -}}
{{- end -}}
