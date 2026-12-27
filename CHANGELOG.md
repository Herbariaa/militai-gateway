# Changelog

## Unreleased

- [ ] Proxy Any2MD / docrag / invest-opt-engine / agent-guard calls through the gateway (#1)
- [ ] API key / user authentication (#2)
- [ ] Prometheus metrics endpoint and Grafana dashboard (#3)

## v0.1.0 — 2026-12-27

- Spring Boot 3.3 / Java 17 gateway with tool registry (`GET /api/tools`), health (`GET /api/health`)
- Tool call records persisted in MySQL (`POST /api/calls`, `GET /api/calls`, `GET /api/calls/stats`)
- Rate limiting: in-memory fixed window for local/dev, Redis fixed window in `docker-compose`
- Bean validation and 400/429 error responses
- Dockerfile (multi-stage build) and docker-compose (MySQL 8 + Redis 7 + gateway)
- 4 MockMvc integration tests using H2 and the in-memory limiter
