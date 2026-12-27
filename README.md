# militai-gateway

MilitAI 的 Spring Boot 网关（Phase 2）：提供工具注册表、调用记录（MySQL）和限流（Redis / 内存）API，为后续把前端工具调用统一收口到后端做准备。

- 状态：**v0.1.0，网关 API、MySQL 持久化、Redis 限流与 4 个集成测试已就绪；尚未代理实际工具请求**（当前 MilitAI 仍是静态站点 + 浏览器内计算 / Any2MD 独立服务）
- 技术栈：Java 17、Spring Boot 3.3、Spring Web、Spring Data JPA、Spring Data Redis、MySQL 8、H2（测试）

## 功能

| 端点 | 说明 |
| --- | --- |
| `GET /api/health` | 健康检查 |
| `GET /api/tools` | 工具注册表：Any2MD、docrag、invest-opt-engine、agent-guard |
| `POST /api/calls` | 记录一次工具调用：`tool`、`action`、`status`（`success`/`failed`/`blocked`）、`latencyMs`、`caller`、`note` |
| `GET /api/calls` | 最近 50 条调用记录 |
| `GET /api/calls/stats` | 总数、成功/失败/拦截数、平均延迟、按工具统计 |

限流：按 `caller`（请求体里的 caller，未提供时取客户端 IP）做固定窗口限流；默认 60 次 / 60 秒；本地默认内存实现，`docker-compose` 使用 Redis 实现。超限返回 `429 {"error":"rate_limited"}`。Redis 不可用时 Redis 限流器会降级为放行（生产环境应加监控告警）。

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
| `PORT` | `8080` | 服务端口 |

## 与 MilitAI 的联动规划

当前 MilitAI 前端（Vue3）的 Any2MD 页面直接调用 Any2MD 服务，docrag / 组合优化 / agent-guard 在浏览器内计算。网关的下一步（Issue #1）是把这些调用改为经过 `/api/tools/{id}/invoke`，由网关完成限流、调用记录、鉴权与工具转发；前端只需在调用成功后向 `/api/calls` 写入统计，或在网关代理时由网关自动记录。

## 已知限制

- 目前只提供注册表、调用记录与限流 API，**还没有实现工具代理转发**。
- 没有用户登录 / API Key 鉴权；`caller` 字段是客户端自报，不能作为安全边界。
- Redis 限流为固定窗口实现，Redis 故障时降级放行；生产环境需要告警和更严格的策略。
- 还没有 Prometheus / Grafana 指标；Kubernetes manifests 也尚未添加。
- 数据库 schema 由 JPA `ddl-auto=update` 管理，生产环境应改为 Flyway / Liquibase 迁移。

## License

[MIT](LICENSE)
