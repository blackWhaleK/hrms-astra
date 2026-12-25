# HRMS Astra 进度

## 当前状态

最新功能基线为 M10-2（`e9adb6a`）。工作台已支持同一会话内切换对话与轨迹。仓库未列出下一开发切片。以下用收尾提交定位历史，当前实现查[架构设计](agnes-java-spec.md)和对应代码。

> **维护约定**：仅在本节展开当前进行中切片的拆解细项与验收记录；切片审阅通过并留存基线后，压缩为“交付记录”中的一行（附收尾 Commit SHA），保持看板长期精简。

## 交付记录

- [x] M0  纯 Java 协议、账本、运行时与内存测试。首个 Git 基线 `d3123f8` 一并包含 M1-1。
- [x] M1  持久化、模型适配、制度检索、HR 查询与 REST/SSE（`7baf415`）。
- [x] M2  审批组、受控写入、跨副本唤醒、查单与人工对账（`8be6167`）。
- [x] M3  Vue 工作台、管理后台、清理任务、探针与 Helm（`fec6768`）。
- [x] M4  HRMS HTTP 适配、超时与熔断（`04aeac3`）。
- [x] M5  存储切至 GaussDB A 模式、无物理外键，通知切至 Redis，ES7 使用 Spring Data（`4d824c7`）。
- [x] M6  双 Profile、BM25 与混合检索、模型档位选择与回合锁定（`5807c00`）。
- [x] M7  无状态 MCP、调用审计与审批回执（`fe40973`）。
- [x] M8  多业务扩展层、招聘简历、场景级 MCP 端点与开关（`3378ea0`）。
- [x] M9  工具副作用分级与工作区（`b8aa93b`）、文件和提问接口（`de027a2`）、交互卡片与共享卷配置（`05f755f`）。
- [x] M10  单侧栏、首屏直发与双源附件（`e2cf98b`），三泳道轨迹与单步对比（`e9adb6a`）。

## 最近维护与验证

2026-12-25 按源码重整项目文档，并完成独立审阅补强：开发要求与热联调移至 `DEVELOPER.md`，架构铁律与停下来确认边界保留在 `AGENTS.md`，架构设计直接引用实现、DDL、配置并补齐外部 MCP 协议调用与排障要点。历史详情可用 `git log -p -- docs/PROGRESS.md` 追溯。

- [x] 文档核对。检查全部 9 份 Markdown 的相对链接、页内锚点、引用类名/测试类名、已删除指南悬挂引用及里程碑提交，核对 7 个插件和 31 个工具名。`git diff --check` 通过。
- [x] `mvn -B -ntp -Dmaven.compiler.failOnWarning=true test` 通过。Maven 与 76 份 Surefire 报告均为 308 项，零失败、错误、跳过和编译警告。
- [x] `npm --prefix astra-web test` 通过 91 项，`npm --prefix astra-web run build` 成功。在临时源码副本运行 `mvn -B -ntp -Pweb -DskipTests clean package`，仅 server 可执行，8 个静态文件与本轮构建逐字节一致。
- [x] `helm lint --strict deploy/helm` 与 4 组 `helm template` 本地渲染通过。本轮未连接真实 HRMS、模型网关、Kubernetes 集群或多节点共享卷。
