{{/* 只渲染允许的配置项，认证和身份头不能经由自定义 headers 注入。 */}}
{{- define "astra.llmEnv" -}}
{{- $llm := .Values.llm -}}
{{- $ds := $llm.providers.deepseek -}}
{{- $xz := $llm.providers.intranet -}}
{{- $headers := $xz.headers -}}
{{- if not (has $llm.defaultProvider (list "deepseek" "intranet")) -}}
  {{- fail "llm.defaultProvider 必须为 deepseek 或 intranet" -}}
{{- end -}}
{{- if not (index $llm.providers $llm.defaultProvider).enabled -}}
  {{- fail "llm.defaultProvider 指定的档位未启用" -}}
{{- end -}}
{{- range $settings := list $llm $ds $xz $headers -}}
  {{- if or (hasKey $settings "apiKey") (hasKey $settings "accessCode") (hasKey $settings "Authorization") -}}
    {{- fail "模型凭据只能通过 existingSecret 注入" -}}
  {{- end -}}
{{- end -}}
- name: ASTRA_LLM_DEFAULT_PROVIDER
  value: {{ $llm.defaultProvider | quote }}
- name: ASTRA_LLM_DEEPSEEK_ENABLED
  value: {{ $ds.enabled | quote }}
- name: ASTRA_LLM_DEEPSEEK_LABEL
  value: {{ $ds.label | quote }}
- name: DEEPSEEK_BASE_URL
  value: {{ $ds.baseUrl | quote }}
- name: DEEPSEEK_COMPLETIONS_PATH
  value: {{ $ds.chatPath | quote }}
- name: DEEPSEEK_MODEL
  value: {{ $ds.model | quote }}
- name: DEEPSEEK_STREAMING_ENABLED
  value: {{ $ds.streamingEnabled | quote }}
- name: DEEPSEEK_TEMPERATURE
  value: {{ $ds.temperature | quote }}
- name: ASTRA_LLM_INTRANET_ENABLED
  value: {{ $xz.enabled | quote }}
- name: ASTRA_LLM_INTRANET_LABEL
  value: {{ $xz.label | quote }}
- name: XZ_LLM_BASE_URL
  value: {{ $xz.baseUrl | quote }}
- name: XZ_LLM_CHAT_PATH
  value: {{ $xz.chatPath | quote }}
- name: XZ_LLM_SSL_SKIP_VERIFY
  value: {{ $xz.sslSkipVerify | quote }}
- name: XZ_LLM_TIMEOUT_MS
  value: {{ $xz.timeoutMs | quote }}
- name: XZ_LLM_MODEL
  value: {{ $xz.model | quote }}
- name: XZ_LLM_TEMPERATURE
  value: {{ $xz.temperature | quote }}
- name: XZ_LLM_MAX_TOKENS
  value: {{ $xz.maxCompletionTokens | quote }}
- name: XZ_LLM_STREAMING_ENABLED
  value: {{ $xz.streamingEnabled | quote }}
- name: XZ_LLM_INCLUDE_STREAM_USAGE
  value: {{ $xz.includeStreamUsage | quote }}
- name: XZ_LLM_TOOL_MESSAGE_MODE
  value: {{ $xz.toolMessageMode | quote }}
- name: XZ_LLM_REQ_SYS_ID
  value: {{ $headers.reqSysId | quote }}
- name: XZ_LLM_SOUR_SYS_ID
  value: {{ $headers.sourSysId | quote }}
- name: XZ_LLM_SERV_ID
  value: {{ $headers.servId | quote }}
- name: XZ_LLM_SUB_SERV_ID
  value: {{ default $xz.model $headers.subServId | quote }}
- name: XZ_LLM_BIZ_SCENARIO
  value: {{ $headers.bizScenario | quote }}
- name: XZ_LLM_BRANCH_ID
  value: {{ $headers.branchId | quote }}
- name: XZ_LLM_USER_ID_TYPE
  value: {{ $headers.userIdType | quote }}
- name: XZ_LLM_INFO
  value: {{ $headers.info | quote }}
- name: XZ_LLM_ENABLE_THINKING
  value: {{ $headers.enableThinking | quote }}
{{- range $key := list "DEEPSEEK_API_KEY" "XZ_LLM_ACCESS_CODE" "LLM_API_KEY" }}
- name: {{ $key }}
  valueFrom:
    secretKeyRef:
      name: {{ required "existingSecret 必填" $.Values.existingSecret | quote }}
      key: {{ $key }}
      optional: true
{{- end }}
{{- end -}}
