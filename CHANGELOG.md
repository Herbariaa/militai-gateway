# Changelog

## Unreleased

- [ ] API key / user authentication (#2)
- [ ] Prometheus metrics endpoint and Grafana dashboard (#3)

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
