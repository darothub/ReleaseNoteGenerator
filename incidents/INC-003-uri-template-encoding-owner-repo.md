# INC-003 — URI template encoding of `owner/repo` slug

**Date:** 2026-05-07
**Phase:** 1
**Severity:** Blocker (all GitHub API calls return 404)
**Status:** Resolved

---

## What I tried to do

After resolving INC-001 (kohsuke replaced with `RestClient`), I wrote the first version of the GitHub Compare API call. The `repo` parameter arrives from the request body as a single `"owner/name"` string (e.g. `"spring-projects/spring-boot"`), and the GitHub Compare endpoint path is:

```
/repos/{owner}/{name}/compare/{base}...{head}
```

I passed the full `repo` string as a single URI template variable:

```kotlin
client.get()
    .uri("/repos/{repo}/compare/{base}...{head}", repo, fromRef, toRef)
```

This compiled cleanly and looked correct.

---

## What happened

Every request to the live endpoint returned:

```json
{"errors": ["404 Not Found: {\"message\": \"Not Found\", \"documentation_url\": \"https://docs.github.com/rest\", \"status\": \"404\"}"]}
```

A clean 404 from GitHub's servers — not a connection failure, not a local error. The HTTP call was reaching GitHub successfully but GitHub couldn't route it.

---

## How I debugged it

**Step 1 — Rule out wrong tags or repo names.**
The 404 came back immediately with no GitHub rate-limit header and no auth error, which meant the request was structurally malformed rather than logically wrong (a wrong tag would return a different error message from GitHub's compare API).

**Step 2 — Reason about what `RestClient.uri(template, vars...)` does.**
Spring's URI template expansion follows RFC 3986: template variable values are percent-encoded. A forward slash `/` in a variable value is encoded as `%2F`. So the actual URL being sent was:

```
GET https://api.github.com/repos/spring-projects%2Fspring-boot/compare/v3.1.0...v3.1.1
```

GitHub's API router treats `owner` and `name` as separate path segments. `spring-projects%2Fspring-boot` is a single path segment containing a literal `%2F` — it doesn't match any route GitHub knows about, hence 404.

**Step 3 — Confirm with a manual curl.**
```bash
# Fails (encoded slash)
curl "https://api.github.com/repos/spring-projects%2Fspring-boot/compare/v3.1.0...v3.1.1"
# → 404

# Works (two separate segments)
curl "https://api.github.com/repos/spring-projects/spring-boot/compare/v3.1.0...v3.1.1"
# → 200
```

Root cause confirmed.

---

## What I learned

- **Spring's URI template expansion always percent-encodes variable values**, including `/`. This is correct per RFC 3986 — a forward slash within a path segment must be encoded to distinguish it from a path separator. The framework has no way to know the `/` in `"spring-projects/spring-boot"` is intended as a path separator rather than literal data.
- **This applies to all Spring HTTP clients** — `RestClient`, `WebClient`, `RestTemplate`, `UriComponentsBuilder`. String interpolation or `String.format()` would not encode, but URI template expansion always does. The behaviour difference bites developers who switch from one to the other.
- **A 404 from an external API on first use is almost always a URL construction problem**, not a missing resource. Check the literal URL being sent before assuming the resource doesn't exist.
- **Validate the URL against the API docs path template before writing code.** GitHub's path is `/repos/{owner}/{repo}/compare/{basehead}` — two separate path segments for owner and repo. Treating them as one was the conceptual mistake.

---

## Solution

Split the `repo` string into `owner` and `name` before constructing the URI, and bind them as separate template variables:

```kotlin
val (owner, name) = repo.split("/", limit = 2)

client.get()
    .uri("/repos/{owner}/{name}/compare/{base}...{head}", owner, name, fromRef, toRef)
```

`limit = 2` on `split` is defensive: even if the input somehow contained more than one `/`, it won't over-split into a third variable and cause an `IndexOutOfBoundsException`.

With this fix, `owner = "spring-projects"` and `name = "spring-boot"` are each encoded individually (neither contains special characters), and the resolved URL is:

```
GET https://api.github.com/repos/spring-projects/spring-boot/compare/v3.1.0...v3.1.1
```

Which GitHub routes correctly and returns the commit comparison data.

**Note:** This split was already required by the original `kohsuke/github-api` version of the fetcher, which used `repo.split("/", limit = 2)` to call `github.getRepository("$owner/$name")`. It got lost when I rewrote the fetcher and assumed the full slug could be passed as-is.
