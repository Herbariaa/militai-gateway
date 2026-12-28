# militai-gateway

MilitAI 的 Spring Boot 网关（Phase 2）：提供工具注册表、调用记录（MySQL）和限流（Redis / 内存）API，为后续把前端工具调用统一收口到后端做准备。

- 状态：**v0.2.0，网关 API、MySQL 持久化、Redis 限流与工具代理转发已就绪**；`POST /api/tools/{id}/invoke` 按可配置后端 URL 转发请求，并自动记录调用、延迟、状态与上游错误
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

限流：按 `caller`（请求体里的 caller，未提供时取客户端 IP）做固定窗口限流；默认 60 次 / 60 秒；本地默认内存实现，`docker-compose` 使用 Redis 实现。超限返回 `429 {"error":"rate_limited"}`。Redis 不可用时 Redis 限流器会降级为放行（生产环境应加监控告警）。

## 工具代理

`POST /api/tools/{id}/invoke` 把请求体转发到 `gateway.proxy.backends.<id>` 配置的**完整上游 URL**（例如 `http://any2md:8000/api/convert`），支持 `any2md`、`docrag`、`invest-opt-engine`、`agent-guard` 四个注册工具。请求头：

- `Content-Type`：透传给上游（缺省 `application/json`）
- `X-Action`：调用记录里的 action（缺省 `invoke`）
- `X-Caller`：调用记录与限流主体（缺省客户端 IP）

行为与映射：

| 场景 | 网关响应 | 记录状态 |
| --- | --- | --- |
| 上游 2xx / 4xx | 透传上游状态码、Content-Type 和响应体；4xx 不重试 | `success` / `failed` |
| 上游 5xx（重试 `max-retries` 次后仍失败） | `502 {"error":"upstream_error","upstreamStatus":500,"attempts":2}` | `failed` |
| 连接超时 / 读取超时 | `504 {"error":"upstream_timeout"}` | `failed` |
| 上游不可达 / 网络 IO 错误 | `502 {"error":"upstream_unreachable"}` | `failed` |
| 工具未注册 | `404 {"error":"tool_not_found"}` | 不记录 |
| 未配置后端 URL | `503 {"error":"upstream_not_configured"}` | `failed` |
| 触发限流 | `429 {"error":"rate_limited"}` | `blocked` |

重试仅针对连接/读取超时、网络 IO 和 5xx；默认最多重试 1 次（共 2 次尝试），指数退避留待后续按需扩展。每次代理都会写入 `tool_calls`，`latencyMs` 是包含重试的总耗时，`note` 记录 `upstream HTTP <status> after <n> attempt(s)` 或错误类别。

启动前为需要的工具配置后端，例如：

```bash
ANY2MD_BACKEND_URL=http://127.0.0.1:8000/api/convert mvn spring-boot:run
curl -X POST http://127.0.0.1:8080/api/tools/any2md/invoke \
  -H 'Content-Type: application/json' -H 'X-Caller: demo' \
  -d '{"url":"https://example.com/a.docx"}'
```

## 快速开始

### Docker Compose（MySQL + Redis + 网关）

```bash
docker compose up --build
curl http://127.0.0.1:8080/api/health
curl http://127.0.0.1:8080/api/tools
curl -X POST http://127.0.0.1:8080/api/calls \
  -H 'Content-Type: application/json' \
  -d '{"tool":"any2md","action":"convert","status":"success","latencyMs":120,"caller":"demo"}'
curl http://127.0.0.1:8080/api/calls/stats
```

### 本地开发

需要一个可用的 MySQL；如果只想跑测试，使用 H2 即可：

```bash
mvn test        # 4 个 MockMvc 集成测试（H2 + 内存限流）
mvn spring-boot:run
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
| `PROXY_CONNECT_TIMEOUT_MS` | `1000` | 上游连接超时 |
| `PROXY_READ_TIMEOUT_MS` | `3000` | 单次上游请求读取超时 |
| `PROXY_MAX_RETRIES` | `1` | 超时/5xx 的最多重试次数（不含首次请求） |
| `PROXY_RETRY_BACKOFF_MS` | `100` | 重试前等待毫秒数 |
| `ANY2MD_BACKEND_URL` / `DOCRAG_BACKEND_URL` / `INVEST_OPT_BACKEND_URL` / `AGENT_GUARD_BACKEND_URL` | 空 | 对应工具的完整上游调用 URL；为空时代理返回 503 |
| `PORT` | `8080` | 服务端口 |

## 与 MilitAI 的联动规划

MilitAI 前端（Vue3）仍默认使用浏览器内计算 / Any2MD 独立服务，静态站点行为不受影响；需要接入网关时用 `VITE_GATEWAY_URL` 开关切换，docrag demo 走 `/api/tools/docrag/invoke`（上游 `/v1/qa`），投资组合 demo 走 `/api/tools/invest-opt-engine/invoke`（上游 `/v1/optimize`），由网关完成限流、调用记录与工具转发，代理调用不需要前端再写 `/api/calls`（鉴权见 Issue #2）。Any2MD 浏览器转换、agent-guard 回放与评测表仍留在本地。

## 已知限制

- 没有用户登录 / API Key 鉴权；`caller` 字段和 `X-Caller` 请求头是客户端自报，不能作为安全边界。
- Redis 限流为固定窗口实现，Redis 故障时降级放行；生产环境需要告警和更严格的策略。
- 还没有 Prometheus / Grafana 指标；Kubernetes manifests 也尚未添加。
- 数据库 schema 由 JPA `ddl-auto=update` 管理，生产环境应改为 Flyway / Liquibase 迁移。

## License

[MIT](LICENSE)
