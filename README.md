# Release Notes Generator

A backend service that generates human-readable, categorized release notes for GitHub repositories. Given a repo and a version range, it produces polished Markdown changelogs using the Anthropic Claude API.

See [CLAUDE.md](CLAUDE.md) for the full project brief, tech stack decisions, and phase plan.

**Status: Phase 1 in progress**

## Quick start

```bash
cp .env.example .env
# fill in ANTHROPIC_API_KEY and GITHUB_TOKEN

./gradlew bootRun
```

```bash
curl -X POST http://localhost:8080/api/v1/generate \
  -H "Content-Type: application/json" \
  -d '{"repo":"spring-projects/spring-boot","fromRef":"v3.1.0","toRef":"v3.1.1"}'
```

## Local infrastructure

```bash
docker compose up -d   # Postgres 16 + pgvector, Langfuse (Phase 3+)
```
