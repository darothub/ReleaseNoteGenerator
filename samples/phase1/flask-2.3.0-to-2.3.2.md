---
repo: pallets/flask
fromRef: 2.3.0
toRef: 2.3.2
commitsAnalyzed: 15
model: claude-sonnet-4-5
inputTokens: 505
outputTokens: 89
costUsd: 0.0029
latencyMs: 3264
---

## What's New

### Security

- Set `Vary: Cookie` header consistently when the session is accessed to prevent caching issues that could expose session data.

### Bug Fixes

- Fix importing `Markup` from `flask` namespace.
- Fix mypy type checking compatibility.

### Other Changes

- Update Werkzeug dependency to latest version.
- Update minimum test environment requirements.