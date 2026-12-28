# Changelog

## v0.4.0 — 2026-12-29

- Added Spring Boot Actuator + Micrometer Prometheus registry; `GET /actuator/prometheus` exposes JVM/HTTP metrics plus custom `gateway_rate_limit_rejections_total{endpoint}` and `gateway_tool_invocations_total{tool,status}` counters (#3).
- Added Prometheus and Grafana services to `docker-compose.yml`, with a provisioned Prometheus datasource and the "MilitAI Gateway" dashboard (request rate, p95 latency, rate-limit rejections, tool outcomes, JVM heap).
- Added metrics unit/integration coverage: custom counter registration, rate-limit counter on 429, tool-invocation counter after proxied success (20 tests total).

## v0.3.0 — 2026-12-29

- Added API key and HS256 JWT authentication for write endpoints (`POST /api/calls`, `POST /api/tools/{id}/invoke`) with per-key tool and operation whitelists (`invoke` / `record`) (#2).
- Missing credentials return 401 `unauthorized`; invalid or expired credentials return 401 `invalid_credentials`; authenticated principals outside their whitelist receive 403 `forbidden`.
- Rate limiting and call records now use the authenticated subject instead of the client-supplied `caller` / `X-Caller` when authentication is enabled.
- Authentication is enabled by default in production config; set `AUTH_ENABLED=false` for local development. Supports `X-API-Key` and `Authorization: Bearer <HS256 JWT>`.
- Added 6 authentication integration tests covering missing/invalid keys, rate-limit identity, tool whitelist enforcement, successful scoped invocation, valid JWT and wrong signature/expiry/issuer.

## v0.2.0 — 2026-12-29

- Added `POST /api/tools/{id}/invoke` proxy forwarding for the four registered tools, with configurable full upstream URLs (`ANY2MD_BACKEND_URL` / `DOCRAG_BACKEND_URL` / `INVEST_OPT_BACKEND_URL` / `AGENT_GUARD_BACKEND_URL`) (#1).
- Every proxied call is recorded in `tool_calls` with total latency, `success`/`failed`/`blocked` status, caller, action and an upstream/error note.
- Added configurable connect/read timeouts, retry count and backoff; timeouts map to 504 `upstream_timeout`, upstream 5xx after retries maps to 502 `upstream_error`, unreachable maps to 502 `upstream_unreachable`, unknown tools to 404, unconfigured backends to 503.
- Added `MockWebServer` integration coverage for success pass-through, timeout + retry, transient 5xx retry success, persistent 5xx mapping, 4xx no-retry pass-through, unknown tool / missing backend.
- MilitAI frontend keeps its default static/browser behavior and opts in through `VITE_GATEWAY_URL`.

## v0.1.0 — 2026-12-27

- Spring Boot 3.3 / Java 17 gateway with tool registry (`GET /api/tools`), health (`GET /api/health`)
- Tool call records persisted in MySQL (`POST /api/calls`, `GET /api/calls`, `GET /api/calls/stats`)
- Rate limiting: in-memory fixed window for local/dev, Redis fixed window in `docker-compose`
- Bean validation and 400/429 error responses
- Dockerfile (multi-stage build) and docker-compose (MySQL 8 + Redis 7 + gateway)
- 4 MockMvc integration tests using H2 and the in-memory limiter
