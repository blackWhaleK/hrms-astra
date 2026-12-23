# 外部业务系统 iframe 嵌入接入指南

本文档面向企业内部各业务系统（自研 HRMS、招聘管理系统、考勤系统、OA 协同门户等）的前端、网关与运维工程师，说明如何以 `<iframe>` 边栏、抽屉或内嵌工作区的方式接入 **HRMS Astra 智能对话工作台**。

---

## 1. 嵌入模式能力边界（独立门户 vs `?embed=1`）

独立门户与 `?embed=1` 嵌入模式共用同一套后端会话账本、场景权限、审批路由与个人工作区沙箱（均按人员唯一标识 `rlzy_id` 严格隔离）。开启 `?embed=1` 后，前端自动切换为无外边距、无圆角边框的紧凑单栏壳层：

| 能力模块 | 独立门户 | `?embed=1` 嵌入模式 | 说明 |
| --- | --- | --- | --- |
| **顶部操作栏** | 展开侧栏、会话标题、`对话 \| 轨迹` 切换、我的文件 | 品牌标识、**我的文件**、**搜索会话**、**新对话**（纯图标紧凑栏） | 适配 `360px` 及以上窄栏，不占用宿主水平空间 |
| **首屏与场景选择** | 支持 | **支持** | 动态问候语、按当前员工可见场景切换快捷提问、首屏直发自动建会话 |
| **双源附件与个人工作区** | 支持 | **支持** | 输入框左下角 `＋` 支持**从本机上传**（单文件 `<= 20MB`）与**从我的文件选择**已有沙箱文件；支持右侧抽屉在线分页预览（MD/TXT/JSON/CSV/XLSX/DOCX/PDF）、下载与移入回收站 |
| **富交互卡片与受控控件** | 支持 | **支持** | 流式安全 Markdown、一键复制回复、模型与活跃耗时脚注、`TodoPlan` 进度条、`ui_render` 图表（含双倍分辨率 PNG 导出）/指标/表格、交付物卡、双向防死锁澄清提问卡（`QuestionCard`）、制度出处抽屉、**L4 工资条按需解锁卡**（零本地存储）、业务审批状态卡及跳链高亮、运行中 `STEER / FOLLOW_UP` 与取消回合 |
| **模型档位切换** | 支持 | **支持** | 位于输入框右下角发送按钮左侧；当服务端仅启用 `<= 1` 个模型档位（如纯内网环境）时自动隐藏 |
| **全局侧栏 / 审批中心 / 管理后台** | 支持 | **自动隐藏并拦截** | 嵌入页仅解析 `#/chat` 视图；访问 `#/approvals`、`#/admin` 自动回退至 `#/chat` |
| **执行轨迹（Trace）** | 支持 | **自动隐藏并拦截** | 嵌入页不展示 `对话 \| 轨迹` 切换器；深链 `#/trace...` 自动规范化为 `#/chat` 且绝不发起 `/trace` 请求 |
| **身份记忆与开发切换器** | 开发态支持 | **彻底禁用** | 嵌入页**绝不读取或写入 `localStorage` 身份缓存**，人员身份严格锁定于当前 URL `rlzy_id` |

---

## 2. 标准嵌入地址与深链路由契约

### 2.1 URL 组成格式

Astra 前端静态资源与 `/api/v1/*` 接口均基于站点根路径（`/`）请求，生产环境建议为 Astra 分配**独立子域名或独立端口**（例如 `https://astra.company.internal`）：

```text
https://<astra-host>/?embed=1&rlzy_id=<当前登录员工rlzy_id>#/chat
```

### 2.2 查询参数（Query Parameters）

| 参数名 | 必填 | 取值规范 | 缺失或非法时的保护行为 |
| --- | --- | --- | --- |
| `embed` | **必填** | 固定字符串 `1`（即 `embed=1`） | 不等于 `1` 时按独立完整门户渲染 |
| `rlzy_id` | **必填** | 宿主系统当前已认证员工的人事唯一标识（去首尾空白后 `1 ~ 64` 字符，严禁包含控制字符；统一使用 `rlzy_id`，不接受 `empId`/`userId` 等别名） | 缺失或非法时前端直接展示 **“嵌入链接缺少身份”** 阻断页，不发起任何后端接口请求；后端目录查无此人时返回 `401` 并展示 **“当前身份未授权”** |

### 2.3 Hash 深链路由（锚点参数）

宿主系统可通过修改 URL `#` 后的 Hash 打开不同上下文：

1. **打开新对话首屏（默认）**
   ```text
   https://astra.company.internal/?embed=1&rlzy_id=RL000108#/chat
   ```
2. **恢复指定历史会话**（`session` 需匹配 `^[A-Za-z0-9_-]{1,64}$`，且必须属于当前 `rlzy_id` 本人，否则后端返回 `403` 越权拦截）
   ```text
   https://astra.company.internal/?embed=1&rlzy_id=RL000108#/chat?session=550e8400-e29b-41d4-a716-446655440000
   ```
3. **打开会话并自动滚动高亮指定审批卡**（适用于从宿主系统待办通知或 MCP 写操作返回的 `PENDING_APPROVAL` 回执跳入查看上下文；若为 `loop_id='astra.mcp'` 的外部 MCP 写会话，页面自动进入只读保护态）
   ```text
   https://astra.company.internal/?embed=1&rlzy_id=RL000108#/chat?session=550e8400-e29b-41d4-a716-446655440000&decision=dec_01J9XYZ
   ```

---

## 3. 前端嵌入代码示例与布局尺寸规范

### 3.1 容器高度与推荐宽度档位

Astra 根节点采用 `height: 100vh; height: 100dvh; display: flex` 全高自适应布局（对话流内部独立滚动、底部输入坞固定），因此**宿主包裹 `<iframe>` 的外层容器必须具有明确高度**（不可依赖 iframe 内容反向撑高）。

已经过多分辨率实测验证的推荐宽度档位：

- **`448px`（推荐标准宽度）**：适合 HRMS、招聘系统、OA 页面右侧常驻或抽屉式智能助手栏，图表、表格与附件菜单舒展清晰；
- **`360px`（紧凑窄栏下限）**：适合小屏笔记本分栏；在 `<= 560px` 宽度下交付物卡片按钮自动收拢为纯图标，避免横向溢出；
- **`560px ~ 100%`（宽栏或独立页签）**：适合需要频繁使用“我的文件”在线预览多列 Excel / CSV 报表的重度分析场景（在线预览抽屉在宽栏下最大可展开至 `720px`）。

### 3.2 原生 HTML 嵌入示例

```html
<div style="width: 448px; height: 100vh; border-left: 1px solid #dce7f4; overflow: hidden;">
  <iframe
    title="Astra 智能助手"
    src="https://astra.company.internal/?embed=1&amp;rlzy_id=RL000108#/chat"
    allow="clipboard-write"
    referrerpolicy="same-origin"
    style="width: 100%; height: 100%; border: 0; display: block;"
  ></iframe>
</div>
```

> **浏览器权限属性说明**：
> - `allow="clipboard-write"`：跨域嵌入时授权助手回复底部的“复制回复”按钮写入剪贴板（若宿主未开启，点击复制时不会报错崩溃，而是温和提示 *“浏览器未允许复制，请手动选择正文”*）；
> - **关于 `sandbox` 属性**：可信内网同企业域下一般无需额外声明 `sandbox`；若宿主安全基线强制在 `<iframe>` 上启用 `sandbox`，**必须**同时放行：`sandbox="allow-scripts allow-same-origin allow-forms allow-downloads allow-modals"`（其中 `allow-downloads` 用于导出工作区文件与图表 PNG，`allow-modals` 用于切换锁定场景与文件移入回收站的二次确认弹窗）。

### 3.3 Vue 3 宿主组件封装示例（含账号切换防串号）

> **重要**：嵌入页在页面初始化（`onMounted`）时锁定 `window.location.search` 中的 `rlzy_id`。当宿主 SPA 发生**登录用户切换或退出登录**时，必须通过 `:key="rlzyId"` 销毁重建 `<iframe>`（或赋新 `src` 且清空旧用户的 `session` 参数），严禁在不同员工之间复用同一个已挂载的 iframe 实例。

```vue
<script setup>
import { computed } from 'vue'

const props = defineProps({
  astraOrigin: { type: String, default: 'https://astra.company.internal' },
  rlzyId: { type: String, required: true },
  sessionKey: { type: String, default: '' },
  decisionId: { type: String, default: '' },
})

const iframeSrc = computed(() => {
  if (!props.rlzyId) return 'about:blank'
  const url = new URL('/', props.astraOrigin)
  url.searchParams.set('embed', '1')
  url.searchParams.set('rlzy_id', props.rlzyId.trim())

  const hashQuery = new URLSearchParams()
  if (props.sessionKey) {
    hashQuery.set('session', props.sessionKey)
    if (props.decisionId) hashQuery.set('decision', props.decisionId)
  }
  const suffix = hashQuery.toString()
  return `${url.toString()}#/chat${suffix ? '?' + suffix : ''}`
})
</script>

<template>
  <aside class="astra-host-panel" aria-label="Astra 智能工作台">
    <iframe
      v-if="rlzyId"
      :key="rlzyId"
      title="Astra 智能对话"
      :src="iframeSrc"
      allow="clipboard-write"
      class="astra-iframe"
    />
  </aside>
</template>

<style scoped>
.astra-host-panel {
  width: 448px;
  height: 100%;
  min-height: 520px;
  border-left: 1px solid #dce7f4;
  background: #ffffff;
}
.astra-iframe {
  width: 100%;
  height: 100%;
  border: 0;
  display: block;
}
</style>
```

---

## 4. 身份传递与网关防篡改安全规范

### 4.1 前后端身份交互链路

1. 宿主通过 iframe URL 传入 `?embed=1&rlzy_id=<A>`；
2. Astra 前端对所有 REST 请求与文件上传自动注入请求头 `X-Rlzy-Id: <A>`；对浏览器原生 `EventSource` SSE 流（`/api/v1/me/stream` 与 `/api/v1/sessions/{id}/stream`）自动携带查询参数 `?rlzy_id=<A>`；
3. Astra 后端 `RlzyIdentityFilter` 解析人员身份（请求头 `X-Rlzy-Id` 优先于查询参数 `rlzy_id`），向 `IdentityDirectory`（`mock` 种子目录或真实 `HttpHrmsGateway` `/identity` 接口）核验角色与管辖部门范围（`DataScope`）。

### 4.2 生产环境防前端改参越权方案（强烈推荐）

由于浏览器地址栏或开发者工具中的 URL 参数可被终端用户观测到，**在生产正式环境中，切勿仅靠浏览器明文 URL 作为唯一信任边界**，推荐在企业统一接入网关（Nginx / Kong / APISIX / SSO 反向代理）实施**“登录态复写请求头 + 前后端双向比对”**：

1. 业务宿主与 Astra 部署在同一父域（如 `*.company.internal`），共享企业 SSO 会话 Cookie；
2. Astra 前置网关校验 SSO Cookie 解析出真实登录人工号 `<RealRlzyId>`，并在转发给 `astra-server` 时**强制覆盖注入请求头**：
   ```nginx
   proxy_set_header X-Rlzy-Id $sso_authenticated_rlzy_id;
   ```
3. **双向一致性熔断保护（Astra 已内置）**：
   - 后端 `RlzyIdentityFilter` 优先取网关覆盖后的 `X-Rlzy-Id`（忽略被篡改的 URL `rlzy_id` 查询参数）；
   - 前端 `portalSession.js` 在收到 `GET /api/v1/me` 返回的 `profile.rlzy_id` 后，强制比对 `profile.rlzy_id === URL 中的 rlzy_id`；一旦发现不一致（例如用户试图手工篡改 iframe `src` 中的 `rlzy_id` 窥探他人），前端立即阻断渲染并提示 **“身份与入口不一致，请从人事门户重新打开工作台”**，不渲染任何业务数据且不建立 SSE 连接。

---

## 5. 反向代理（Nginx / Ingress）必配清单

其他业务系统通过 iframe 跨域或跨子域嵌入 Astra 时，Astra 前置的 Nginx 或 Kubernetes Ingress **必须核对以下 3 项配置**：

### 5.1 允许指定业务系统域名 iframe 嵌入（CSP `frame-ancestors`）

部分企业 Nginx 全局基线会默认注入 `X-Frame-Options: DENY`（或跨子域时注入 `SAMEORIGIN`），导致宿主页面 iframe 空白报错 `Refused to display ... in a frame`。请在 Astra 的 `server` 块显式清理冲突头并通过标准 `Content-Security-Policy: frame-ancestors` 白名单精确授权允许嵌入的业务系统源：

```nginx
server {
    listen 443 ssl;
    server_name astra.company.internal;

    # 1. 仅允许受信任的内部业务系统通过 iframe 嵌入 Astra（按实际宿主域名替换）
    proxy_hide_header X-Frame-Options;
    add_header Content-Security-Policy "frame-ancestors 'self' https://hrms.company.internal https://recruit.company.internal https://oa.company.internal;" always;

    # 2. 对齐个人工作区批量上传请求体积上限（默认 25MB，单文件上限 20MB）
    client_max_body_size 25m;

    # 3. SSE 流式输出与审批唤醒专用通道（严禁开启代理缓冲！）
    location ~ ^/api/v1/(me/stream|sessions/[^/]+/stream)$ {
        proxy_pass http://astra_backend;
        proxy_http_version 1.1;
        proxy_set_header Connection "";
        proxy_set_header Host $host;
        proxy_set_header X-Forwarded-For $proxy_add_x_forwarded_for;
        proxy_set_header X-Forwarded-Proto $scheme;

        proxy_buffering off;
        proxy_cache off;
        chunked_transfer_encoding off;
        proxy_read_timeout 3600s;
        proxy_send_timeout 3600s;
    }

    # 4. 常规 REST 接口与前端静态资源
    location / {
        proxy_pass http://astra_backend;
        proxy_http_version 1.1;
        proxy_set_header Host $host;
        proxy_set_header X-Forwarded-For $proxy_add_x_forwarded_for;
        proxy_set_header X-Forwarded-Proto $scheme;
        proxy_read_timeout 120s;
    }
}
```

> **HTTPS 与混合内容提醒**：若宿主业务系统运行在 `https://` 下，Astra 的嵌入地址也**必须使用 `https://`**，否则现代浏览器会直接拦截 Mixed Content 混合内容请求。

---

## 6. 接入联调自检与常见问题排查

| 现象 | 根因定位 | 解决措施 |
| --- | --- | --- |
| iframe 区域空白，控制台报 `Refused to frame` / `X-Frame-Options` | 前置网关或安全设备默认携带了 `X-Frame-Options: DENY / SAMEORIGIN` | 按第 5.1 节移除 `X-Frame-Options` 并配置 `Content-Security-Policy: frame-ancestors` 白名单 |
| 页面提示 **“嵌入链接缺少身份”** | URL 漏传 `rlzy_id`、拼错参数名（如写成了 `userId`）或把 `?embed=1&rlzy_id=...` 误写到了 `#/chat` 之后 | 确保查询参数位于 `#` 之前：`/?embed=1&rlzy_id=RL000108#/chat` |
| 页面提示 **“身份与入口不一致”** | 接入网关注入的 `X-Rlzy-Id` 与 iframe URL 中的 `rlzy_id` 不匹配 | 核对宿主前端拼接的当前登录人工号与 SSO 网关注入的工号字段是否一致 |
| 页面提示 **“当前身份未授权”** | `ASTRA_HRMS_MODE=http` 下自研 HRMS `/identity` 接口对该 `rlzy_id` 返回了 `404/204`，或 `mock` 模式下传入了不在 35 名种子员工内的工号 | `mock` 联调可使用 `RL000012`（普通员工）、`RL000005`（部门经理）、`RL000003`（HRBP）、`RL000001`（管理员）；`http` 模式核对 [HRMS HTTP 对接契约](hrms-http-integration.md) |
| 助手不逐字流式输出，而是等整段结束后一次性弹出 | Nginx / Ingress 对 `/stream` 路径开启了 `proxy_buffering on` | 按第 5.1 节为 SSE 路径配置 `proxy_buffering off;` 与 `proxy_read_timeout 3600s;` |
| 对话区域无法上下滚动或底部输入框被裁切 | 宿主外层容器未设高度，或外层父容器缺少 `min-height: 0 / overflow: hidden` | 确保 `<iframe>` 的直接父容器具有明确像素/视口高度（如 `height: 100vh` 或 Flex `flex: 1; min-height: 0`） |
| 上传超 1MB 文件时报 `413 Request Entity Too Large` | Nginx 默认 `client_max_body_size` 为 `1m` | 将 Nginx `client_max_body_size` 调至 `25m`（Kubernetes 环境已由 Helm `ingress.yaml` 自动同步 `workspace.maxRequestBytes`） |
