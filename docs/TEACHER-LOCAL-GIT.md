# Teacher local Git through the Gateway

Practical Challenge owns bootstrap exchange, device credentials, repository access,
professor role and challenge ownership. The Gateway delegates authentication of
exact desktop requests to that service. Browser authorization management continues
to require the normal JWT/cookie session. A desktop exemption grants no repository
access by itself.

## Routes and authentication

All paths below start with `/api/practical-challenge`. The full path and query are
forwarded unchanged. `{id}` and `{authorization_id}` are canonical lowercase UUIDs.

| Method | Path | Gateway authentication |
|---|---|---|
| GET, POST | `/challenges/{id}/git-local/authorizations` | Browser session |
| DELETE | `/challenges/{id}/git-local/authorizations/{authorization_id}` | Browser session |
| POST | `/git-local/bootstrap/exchange` | Delegated bootstrap credential |
| GET | `/challenges/{id}/git-local/repository.git/info/refs?service=git-upload-pack` | Delegated Basic credential |
| GET | `/challenges/{id}/git-local/repository.git/info/refs?service=git-receive-pack` | Delegated Basic credential |
| POST | `/challenges/{id}/git-local/repository.git/git-upload-pack` | Delegated Basic credential |
| POST | `/challenges/{id}/git-local/repository.git/git-receive-pack` | Delegated Basic credential |

Only the five desktop combinations bypass browser authentication. Extra query
parameters, duplicate services, other methods, malformed IDs, encoded paths,
matrix parameters and extra suffixes do not qualify. Exchange and pack POSTs
accept no query parameters. Stale browser cookies or Bearer tokens do not replace
the backend's desktop credential checks. Management has no such exemption.

The Gateway removes all client-supplied reserved identity headers. For browser
requests it propagates its verified identity; desktop requests carry no fabricated
user identity. Basic authorization, Git-Protocol, Accept, request bodies, response
bodies, backend statuses, WWW-Authenticate and Cache-Control are preserved.
CallerAddressFilter supplies the verified source address and the outbound filter
sends a single trusted X-Forwarded-For value. Only configured trusted proxies may
influence source-address resolution.

## Routing and limits

The routes exist only while `practical-challenge-service` is in
`gateway.routing.allowlist`. Stable Java routes take precedence over generic
routes. They do not rewrite paths, select variants, cache or aggregate Git bodies,
retry requests, or attach the generic three-second circuit-breaker deadline.
Backend errors pass through. Unreachable or missing instances produce a Gateway
Problem Details 503 with Retry-After. A failure after response commitment closes
the stream; a second JSON response cannot replace bytes already sent.

Git transfers use their own concurrency lane, separate from student assessment.
A permit remains held through response completion, cancellation or failure.
Request byte limits apply to Content-Length and streamed chunked uploads.
Exchange uses a smaller bounded profile; management uses the same timeout and
request-byte settings. Browser management retains ordinary
session guards and destination admission. Student assessment policies are unchanged.

Configuration is bound with defaults; no application.yml change is needed.

| Property under `gateway.teacher-git-transport` | Default |
|---|---|
| `git-max-concurrent` | 50 |
| `git-header-timeout` | 300s (minimum 120s) |
| `git-response-idle-timeout` | 300s |
| `git-max-duration` | 30m |
| `connect-timeout` | 5s |
| `max-request-bytes` | 52428800 (50 MiB) |
| `exchange-timeout` | 30s |
| `exchange-max-request-bytes` | 1048576 (1 MiB) |
| `overload-retry-after` | 5s |
| `unavailable-retry-after` | 10s |

The backend's own credential, payload and execution limits still apply. Align
Gateway deadlines and reverse-proxy settings with any backend limit changes.

## Shared bootstrap attempt budget

Only the exact exchange POST consumes this budget. A Redis Lua script atomically
checks and increments per-source and global fixed-window counters. Every Gateway
replica must use the same Redis and namespace. This is an attempt budget, including
unsuccessful exchanges; it contains no bootstrap code, credential or token.

| Property under `gateway.teacher-git-exchange` | Default |
|---|---|
| `max-attempts-per-source` | 10 |
| `max-attempts-global` | 100 |
| `window` | 1m |
| `redis-timeout` | 2s |
| `retry-after` | 1m |

Exhaustion returns Problem Details 429 with Retry-After. Redis failure or timeout
fails closed with 503. Keys use `gateway:teacher-git:exchange:{budget}:source:`
and `gateway:teacher-git:exchange:{budget}:global`; the shared hash tag permits
atomic execution in Redis Cluster. Source addresses come from trusted caller
resolution, never an arbitrary header or credential value.

Failed Basic credential attempts on the Git transport endpoints are not
rate-limited by the Gateway. Only bootstrap exchange consumes the shared attempt
budget above; credential validation and any additional protection for Git Basic
attempts belong to Practical Challenge.

## Deployment acceptance

Deploy a compatible Practical Challenge version (PR245 contract), configure its
canonical HTTPS teacher-Git URL, retain the allowlist entry, and verify that nginx
forwards Basic and Git headers and permits the required body size and deadlines.
The current browser topology is same-origin through nginx on port 3000 and needs
no CORS change. A separately hosted SPA would require its own reviewed CORS setup.

Repository tests use real Redis and HTTP downstream fixtures. Before declaring
platform acceptance, test the deployed bootstrap, clone, fetch and push flow,
credential revocation, Git Credential Manager on supported systems, and nginx
streaming/timeouts. Those checks require the real stack; Gateway tests cannot
establish frontend or desktop E2E behavior. Revalidate organization-context
integration if the separate Gateway PR68 lands first.
