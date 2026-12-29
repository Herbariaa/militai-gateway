# militai-gateway

MilitAI 的 Spring Boot 网关：把工具注册表、调用记录（MySQL）、限流（Redis / 内存）、经鉴权的工具代理与可观测性统一到一个后端入口。

- 状态：**v0.4.0，网关 API、MySQL 持久化、Redis 限流、工具代理转发、API Key / JWT 鉴权与 Prometheus 指标 / Grafana 看板已就绪**；写接口按认证主体的工具/操作白名单授权，限流与调用记录使用认证主体
- 技术栈：Java 17、Spring Boot 3.3、Spring Web、Spring Data JPA、Spring Data Redis、MySQL 8、H2（测试）

## 功能

| 端点 | 说明 |
| --- | --- |
| `GET /api/health` | 健康检查 |
| `GET /api/tools` | 工具注册表：Any2MD、docrag、invest-opt-engine、agent-guard |
| `POST /api/calls` | 记录一次工具调用：`tool`、`action`、`status`（`success`/`failed`/`blocked`）、`latencyMs`、`caller`、`note` |
| `POST /api/tools/{id}/invoke` | 代理转发到 `gateway.proxy.backends.<id>` 配置的上游 URL；原样返回 2xx/4xx 响应，自动记录每次调用 |
| `GET /api/calls` | 最近 50 条调用记录 |
| `GET /api/calls/stats` | 总数、成功/失败/拦截数、平均延迟、按工具统计 |
| `GET /actuator/health` | 存活探针（不暴露内部细节） |
| `GET /actuator/prometheus` | Prometheus 指标：JVM、HTTP 服务端请求计数与延迟直方图，以及网关自定义计数 |

限流：鉴权开启时按认证主体（API Key 的 subject 或 JWT 的 `sub`）做固定窗口限流，客户端自报的 `caller` / `X-Caller` 不再作为限流或记录身份；`AUTH_ENABLED=false` 的本地开发模式才回退到 `caller` / `X-Caller` / 客户端 IP。默认 60 次 / 60 秒；本地默认内存实现，`docker-compose` 使用 Redis 实现。超限返回 `429 {"error":"rate_limited"}`。Redis 不可用时 Redis 限流器会降级为放行（生产环境应加监控告警）。

## 鉴权

写接口（`POST /api/calls`、`POST /api/tools/{id}/invoke`）默认要求凭证（`AUTH_ENABLED=true`）；`GET /api/health`、`/api/tools`、`/api/calls`、`/api/calls/stats` 保持公开。未提供凭证返回 `401 {"error":"unauthorized"}`，凭证错误或过期返回 `401 {"error":"invalid_credentials"}`，超出白名单返回 `403 {"error":"forbidden"}`。本地开发可设置 `AUTH_ENABLED=false` 关闭鉴权。

支持两种凭证：

1. **API Key**：请求头 `X-API-Key: <key>`。白名单通过 `AUTH_API_KEYS` 配置，条目用 `;` 分隔，字段用 `:` 分隔，列表字段用 `|` 分隔：

   ```text
   key:subject:tools:ops
   ```

   - `tools`：`*` 或允许调用的工具 id 列表，如 `docrag|invest-opt-engine`
   - `ops`：`*` 或允许的操作，当前为 `invoke`（代理调用）与 `record`（`POST /api/calls`）

   示例：`AUTH_API_KEYS='frontend-key:frontend:docrag|invest-opt-engine:invoke|record;admin-key:admin:*:*'`

2. **JWT**：请求头 `Authorization: Bearer <token>`，使用 HS256 共享密钥 `AUTH_JWT_SECRET`（至少 32 字节，留空则禁用 JWT），可校验 `AUTH_JWT_ISSUER`（默认 `militai`）。Payload 需包含 `sub`、`exp`（Unix 秒，未过期）、`iss`（与配置一致）、`tools` 与 `ops`（字符串或数组，与 API Key 白名单语义相同）。示例 claims：

   ```json
   {"sub":"frontend","iss":"militai","exp":1893456000,"tools":["docrag"],"ops":["invoke"]}
   ```

   已配置的 JWT **不支持** `alg: none` 或其他算法，只接受 HS256。

## 工具代理

`POST /api/tools/{id}/invoke` 把请求体转发到 `gateway.proxy.backends.<id>` 配置的**完整上游 URL**（例如 `http://any2md:8000/api/convert`），支持 `any2md`、`docrag`、`invest-opt-engine`、`agent-guard` 四个注册工具。请求头：

- `Content-Type`：透传给上游（缺省 `application/json`）
- `X-Action`：调用记录里的 action（缺省 `invoke`）
- `X-Caller`：客户端自报标识；`AUTH_ENABLED=false` 时作为限流与调用记录的回退身份（缺省客户端 IP）；开启鉴权时使用认证主体

行为与映射：

| 场景 | 网关响应 | 记录状态 |
| --- | --- | --- |
| 上游 2xx / 4xx | 透传上游状态码、Content-Type 和响应体；4xx 不重试 | `success` / `failed` |
| 上游 5xx（重试 `max-retries` 次后仍失败） | `502 {"error":"upstream_error","upstreamStatus":500,"attempts":2}` | `failed` |
| 连接超时 / 读取超时 | `504 {"error":"upstream_timeout"}` | `failed` |
| 上游不可达 / 网络 IO 错误 | `502 {"error":"upstream_unreachable"}` | `failed` |
| 工具未注册 | `404 {"error":"tool_not_found"}` | 不记录 |
| 未配置后端 URL | `503 {"error":"upstream_not_configured"}` | `failed` |
| 未认证 / 凭证无效 | `401` | 不转发、不记录 |
| 认证主体无该工具/操作权限 | `403 {"error":"forbidden"}` | 不转发、不记录 |
| 触发限流 | `429 {"error":"rate_limited"}` | `blocked` |

重试仅针对连接/读取超时、网络 IO 和 5xx；默认最多重试 1 次（共 2 次尝试），指数退避留待后续按需扩展。每次代理都会写入 `tool_calls`，`latencyMs` 是包含重试的总耗时，`note` 记录 `upstream HTTP <status> after <n> attempt(s)` 或错误类别。

启动前为需要的工具配置后端，例如：

```bash
ANY2MD_BACKEND_URL=http://127.0.0.1:8000/api/convert \
AUTH_API_KEYS='demo-key:demo:*:*' mvn spring-boot:run
curl -X POST http://127.0.0.1:8080/api/tools/any2md/invoke \
  -H 'Content-Type: application/json' -H 'X-API-Key: demo-key' \
  -d '{"url":"https://example.com/a.docx"}'
```

## 快速开始

### Docker Compose（MySQL + Redis + 网关 + Prometheus + Grafana）

```bash
AUTH_API_KEYS='demo-key:demo:*:*' docker compose up --build
curl http://127.0.0.1:8080/api/health
curl http://127.0.0.1:8080/api/tools
curl -X POST http://127.0.0.1:8080/api/calls \
  -H 'Content-Type: application/json' -H 'X-API-Key: demo-key' \
  -d '{"tool":"any2md","action":"convert","status":"success","latencyMs":120,"caller":"demo"}'
curl http://127.0.0.1:8080/api/calls/stats
```

### 本地开发

需要一个可用的 MySQL；如果只想跑测试，使用 H2 即可：

```bash
mvn test        # 20 个单元 / MockMvc / MockWebServer 测试（H2 + 内存限流；测试配置默认关闭鉴权）
AUTH_ENABLED=false mvn spring-boot:run   # 本地开发可关闭鉴权
```

环境变量：

| 变量 | 默认值 | 说明 |
| --- | --- | --- |
| `DB_URL` | `jdbc:mysql://localhost:3306/militai...` | JDBC URL |
| `DB_USER` / `DB_PASSWORD` | `militai` / `militai` | 数据库账号 |
| `REDIS_HOST` / `REDIS_PORT` | `localhost` / `6379` | Redis |
| `RATE_LIMIT_BACKEND` | `memory` | `memory` 或 `redis` |
| `RATE_LIMIT_LIMIT` | `60` | 每个窗口允许的请求数 |
| `RATE_LIMIT_WINDOW_SECONDS` | `60` | 窗口秒数 |
| `AUTH_ENABLED` | `true` | 是否要求写接口鉴权；本地开发可设为 `false` |
| `AUTH_API_KEYS` | 空 | API Key 白名单：`key:subject:tools:ops;...`，`tools`/`ops` 用 `\|` 分隔，`*` 表示全部 |
| `AUTH_JWT_SECRET` | 空 | HS256 JWT 共享密钥（至少 32 字节）；为空时不接受 JWT |
| `AUTH_JWT_ISSUER` | `militai` | JWT `iss` 校验值 |
| `PROXY_CONNECT_TIMEOUT_MS` | `1000` | 上游连接超时 |
| `PROXY_READ_TIMEOUT_MS` | `3000` | 单次上游请求读取超时 |
| `PROXY_MAX_RETRIES` | `1` | 超时/5xx 的最多重试次数（不含首次请求） |
| `PROXY_RETRY_BACKOFF_MS` | `100` | 重试前等待毫秒数 |
| `ANY2MD_BACKEND_URL` / `DOCRAG_BACKEND_URL` / `INVEST_OPT_BACKEND_URL` / `AGENT_GUARD_BACKEND_URL` | 空 | 对应工具的完整上游调用 URL；为空时代理返回 503 |
| `PORT` | `8080` | 服务端口 |

## 可观测性（Prometheus + Grafana）

`docker compose up -d --build` 会一并启动 Prometheus（http://localhost:9090）和 Grafana（http://localhost:3000，默认 `admin` / `admin`，可用 `GRAFANA_ADMIN_PASSWORD` 覆盖）。Prometheus 每 15 秒抓取网关的 `GET /actuator/prometheus`；Grafana 自动配置 Prometheus 数据源，并在 **MilitAI** 文件夹预置 **MilitAI Gateway** 看板。

网关暴露的关键指标：

| 指标 | 含义 |
| --- | --- |
| `http_server_requests_seconds_count` / `_bucket` | 按 `method` / `uri` / `status` 的请求计数与延迟直方图（Actuator 自动提供） |
| `gateway_rate_limit_rejections_total{endpoint}` | 被限流拒绝的请求数，`endpoint` 为 `calls` 或 `invoke` |
| `gateway_tool_invocations_total{tool,status}` | 代理工具调用次数，`status` 为 `success` / `failed` / `blocked` |
| `jvm_memory_used_bytes` 等 | JVM 运行时指标（Actuator 自动提供） |

看板面板：HTTP 请求速率、HTTP p95 延迟、限流拒绝对端点的速率、按工具与结果拆分的调用速率、JVM 堆内存。`GET /actuator/health` 不返回内部细节；Prometheus 端点只读公开，生产部署时应在反向代理层限制访问。

## 与 MilitAI 的联动规划

MilitAI 前端（Vue3）仍默认使用浏览器内计算 / Any2MD 独立服务，静态站点行为不受影响；需要接入网关时用 `VITE_GATEWAY_URL` 开关切换，docrag demo 走 `/api/tools/docrag/invoke`（上游 `/v1/qa`），投资组合 demo 走 `/api/tools/invest-opt-engine/invoke`（上游 `/v1/optimize`），由网关完成鉴权、限流、调用记录与工具转发，代理调用不需要前端再写 `/api/calls`。前端可用 `VITE_GATEWAY_API_KEY` 自动附带 `X-API-Key`；Any2MD 浏览器转换、agent-guard 回放与评测表仍留在本地。

## 已知限制

- 鉴权支持静态 API Key 白名单与 HS256 JWT，尚未提供密钥轮换、撤销、OIDC/JWKS 或按用户的 RBAC；读取接口保持公开。
- Redis 限流为固定窗口实现，Redis 故障时降级放行；生产环境需要告警和更严格的策略。
- Kubernetes manifests 与预置告警规则尚未添加；当前已提供 Prometheus 指标和预置 Grafana 看板。
- 数据库 schema 由 JPA `ddl-auto=update` 管理，生产环境应改为 Flyway / Liquibase 迁移。

## License

[MIT](LICENSE)
