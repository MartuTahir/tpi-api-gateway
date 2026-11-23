# api-gateway — operational reference

How the gateway works, what it needs from a service that wants to be routed
through it, and every knob it exposes. The reasoning behind each decision lives
in [SPEC-api-gateway.md](SPEC-api-gateway.md) (`DEC-xx`); this file is the
short, factual version.

---

## 1. Position in the topology

```
browser ──▶ nginx :3000 ──▶ api-gateway :8080 ──▶ lb://{service-id}
                (same origin)      │                  (Eureka)
                                   ├──▶ Redis        (sessions, organizations, and assessment keys, read only)
                                   └──▶ users-service JWKS (signature keys)
```

- **The gateway is the only process that publishes a port.** Microservices use
  `expose:` and never `ports:`. That is precisely what makes it safe for them to
  trust the `X-*` identity headers: nothing can reach them except through here.
- nginx proxies only `/api/`, `/.well-known/` and `/dev/` to the gateway.
  Anything else falls into the Angular SPA.
- Ports: **8080** traffic, **8081** management (`/actuator/health`, `/info`,
  `/prometheus`).
- There is **no CORS configuration on purpose**: front and API share the origin
  `:3000`, so there is no preflight. If the gateway is ever exposed directly,
  CORS has to be implemented then — an `OPTIONS` without `Authorization` dies on
  the guards with 401.

---

## 2. Request lifecycle

Two different orderings are in play, and they are not interchangeable:

| # | Component | Kind / order | What it does |
|---|---|---|---|
| 1 | `SecurityConfig` chain | `WebFilter` @ -100 | Extracts the raw JWT, decodes it, validates signature + `exp` + `iss`. Public patterns are `permitAll`. |
| 2 | `SessionGuard` | `WebFilter` @ 0 | Concurrent sessions: the token's `sid` must have its own key `session:{userId}:{sid}` in Redis. Skips public routes by asking `PublicRouteMatcher` itself. |
| 2a | `AssessmentTransportLifecycleFilter` | `GlobalFilter` @ -2 | Special Git/SSE response idle deadline, upstream reachability problem, and permit release after the response body finishes. |
| 3 | `AssessmentRevocationGuard` | `WebFilter` @ 5 | For `type=assessment`, validates shape/channel then reads `assessment:<aid>` once. Present means active; absent means revoked; read failure is 503. |
| 4 | `CorrelationIdFilter` | `GlobalFilter` @ 10 | `X-Request-Id` and `traceparent`, preserved or generated. |
| 5 | `LoggingFilter` | `GlobalFilter` @ 20 | One line per request. Never bodies, tokens or `Authorization`. |
| 6 | `PublicRouteGuard` | `GlobalFilter` @ 30 | Marks the exchange public/private (`/api/*/public/**`). |
| 7 | `PrivateRouteGuard` | `GlobalFilter` @ 40 | Token shape and channel for private routes; checks assessment shape before publishing the JWT. |
| 8 | `AccountStateGuard` | `GlobalFilter` @ 50 | Coarse account-state gate (`est`, `pwd`, `onb`) for people. |
| 9 | `ServiceAudienceFilter` | `GlobalFilter` @ 60 | Checks service and assessment audiences against the resolved destination. |
| 10 | `InternalAuthzRouteGuard` | `GlobalFilter` @ 61 | Requires a service token with `users.authz.read` for `/api/users/internal/authz/**`. |
| 11 | `OrganizationServiceGuard` | `GlobalFilter` @ 65 | Classifies the route, compares `organization_id` with the signed claim, requires service tenant context, checks Redis status, then applies the D-O2 service matrix. |
| 12 | `IdentityPropagationFilter` | `GlobalFilter` @ 70 | Strips reserved identity headers and injects derived values. |
| 13 | `CallerAddressFilter` | `GlobalFilter` @ 75 | Caches the trusted caller address for practical-challenge routes. |
| 14 | `RateLimitFilter` | `GlobalFilter` @ 80 | Token bucket on configured expensive routes. |
| 15 | `AssessmentTransportAdmissionFilter` | `GlobalFilter` @ 89 | Independent, zero-wait Git/SSE semaphores; saturation is `service-overloaded`. |
| 16 | `BulkheadFilter` | `GlobalFilter` @ 90 | One semaphore per ordinary destination; special transports bypass this profile. |
| 17 | `Retry` → `CircuitBreaker` | route filters @ 1 | Generic routes use GET-only default Retry outside the per-route breaker. Special Java transport routes have neither filter. |

Facts that are part of the contract, not implementation detail:

- **Spring Security runs before every `GlobalFilter`.** The guards hang off an
  already validated `Jwt`; without that premise none of them mean anything.
- **All `WebFilter`s run before any `GlobalFilter`.** That is why `SessionGuard`
  and `AssessmentRevocationGuard` are mechanically ahead of `PublicRouteGuard`, even though the
  logical reading is the other way round. `SessionGuard` therefore cannot read
  `PublicRouteGuard`'s attribute and consults `PublicRouteMatcher` directly —
  both paths share one definition of "public".
- **The route is already resolved when the `GlobalFilter` chain starts**, so
  the audience, organization, caller-address, and rate-limit filters can read
  the destination.
- **`ServiceAudienceFilter` runs before `IdentityPropagationFilter`**, always.
  Injecting identity headers from a token whose `aud` has not been checked
  would break anti-spoofing.
- `PipelineOrderIT` pins all of the above. It verifies the order the filters
  *actually* run in, not the one they declare.
- On special routes the lifecycle filter is outside `NettyWriteResponseFilter`;
  its permit therefore remains held until the streamed response completes or
  terminates, including cancellation and failure.

Assessment shape and revocation failures happen in the order-5 WebFilter, before
the correlation and logging GlobalFilters. Those early problem responses do not
have a generated request id unless the caller supplied a valid one.

---

## 3. Routing and the allowlist

### The rule

Routes are generated **in Java** by `AllowlistRouteLocator`, one per entry of
`gateway.routing.allowlist`:

```
users-service  ──▶  id=allowlist-users-service
                    uri=lb://users-service
                    Path=/api/users/**
```

The path segment is derived from the service id: lowercase, minus the
`-service` suffix. The derivation goes **one way only** — the gateway never
rebuilds a service id from a path segment.

- **Registering in Eureka does not expose a service.** Until its service id is
  in the allowlist, `/api/{name}/**` returns **404**. Deliberate friction.
- `api-gateway` and `eureka-server` in the allowlist are rejected at **startup**
  — routing infrastructure through the gateway is a loop.
- **The path is not rewritten.** The destination receives the full URL, prefix
  included.
- A service token's signed UUID `org_id` is the only source of its organization
  header. `IdentityPropagationFilter` first removes every incoming
  `X-Organization-Id`; it then writes the claim value for a service or person
  token. A service token without a valid organization on a `SERVICE_TENANT`
  route gets `403 organization-required` before the micro is called.
- On a `PLATFORM` route, a service token without `org_id` can reach the
  destination when its audience matches; the destination enforces permissions.
- A private request's optional `organization_id` query parameter is parsed as
  one canonical UUID and compared with the token claim. Malformed or repeated
  values return 400. A mismatch returns 403 `organization-mismatch` before
  Redis is read, so the response does not reveal whether either organization
  exists. An absent or equal value passes; the query never supplies context.
- Route classes are configured under
  `gateway.routing.organization-route-classes` as method/path patterns.
  `PUBLIC` uses the existing `PublicRouteMatcher`; `PLATFORM`,
  `SERVICE_INTERNAL`, `SERVICE_ORGLESS`, and `SERVICE_TENANT` use the
  configured patterns. The most specific matching method/path pattern wins, so
  an exact tenant route can override a broader orgless pattern.
- `PLATFORM` currently covers `/api/users/platform/**`, the configured admin
  and audit routes, user self-service, auth, permissions catalogue, packs, and
  access paths. A person without `org_id` can use those paths; other
  organization routes keep the existing generic 404 behavior.
- `SERVICE_ORGLESS` covers authenticated service paths that do not carry
  organization context: `/api/users/internal/authz/**` and
  `/api/practical-challenge/assessment/**` for any method, plus the configured
  global parameter `GET` paths listed below. The authz path still requires a
  service token with audience `users-service` and scope `users.authz.read`;
  assessment transports keep their existing token contract without tenant
  context.
- `SERVICE_INTERNAL` covers `/api/llm/internal/**`. Only a client-credentials
  service token with audience `llm-service` and a signed `org_id` may pass.
  Person and assessment tokens are rejected with 403 `access-denied`; a
  service token without an organization is rejected with 403
  `organization-required`. The gateway forwards `X-Service-Id`,
  `X-Service-Scopes` and the signed `X-Organization-Id`, but does not evaluate
  the LLM credit scopes: that authorization stays at LLM (R3), where the
  allowed services and scopes are empty by default and therefore fail closed.
- `PUBLIC` includes `/api/{name}/public/**` and `/.well-known/**`; service-token
  issuance at `POST /api/users/public/auth/token` is public at the gateway.
  JWKS `/.well-known/jwks.json` also uses that existing public matcher.
  Actuator health and Prometheus stay on the configured management port and do
  not pass through dynamic service routes.
- Organization status comes from `organization:{uuid}:status` in Redis. The
  gateway expects the Users-side status publisher to write `ACTIVE` when
  creating or reactivating an organization and `SUSPENDED` when suspending it.
  A valid organization claim is checked against Redis. Suspended organizations
  return 401 `session-closed`; missing, unknown, or unreadable status returns
  503 with `Retry-After`. Resolved values are cached for the configured TTL
  (3 seconds by default); Redis failures are not cached. After an active state,
  the D-O2 service matrix still returns generic 404 `route-not-found` for an
  unlisted organization or disabled service.
- `GET /api/users/internal/authz/users/{id}/permissions` passes through without
  path rewriting only for a service token with audience `users-service` and
  scope `users.authz.read`. Person sessions and service tokens in cookies are
  rejected; Users remains responsible for the permission calculation.
- A service on the allowlist with **no UP instances returns 503 + `Retry-After`**,
  never 404. The route exists even when the instance does not.
- There is no `/actuator/gateway/routes` endpoint (it is not registered in this
  Spring Cloud version). Ask the door instead — see §9.

### Route conventions

| Path | Token |
|---|---|
| `/api/{name}/public/**` | none — anonymous |
| `/api/users/public/auth/token` | none at the gateway — Users validates the service client |
| `/api/{name}/**` | person token (cookie), service or assessment token (header) |
| `/api/llm/internal/**` | service token (header) only; audience `llm-service` and signed `org_id` required |
| `/api/practical-challenge/assessment/git/**` | private; practical-challenge Git Smart HTTP |
| configured `/api/practical-challenge/assessment/...` SSE path | private; absent by default and staged behind a flag |
| `/.well-known/jwks.json` | none — static route to `lb://users-service` |
| `/api/docs/**` | none — the Swagger screen for the whole subsystem |
| `/fallback/**` | none — internal circuit-breaker destination |
| `/actuator/health/**`, `/actuator/prometheus` | none |

### Organization-context classes

The route-class list extends the existing `gateway.routing` configuration and
does not replace the service allowlist. Each configured entry has `method`
and `path`; `method: '*'` matches every verb. Public classification runs
through `PublicRouteMatcher` before these patterns. Among configured matches,
the most specific method/path pattern wins. Current declarations are:

| Class | Current path declaration |
|---|---|
| `PUBLIC` | Existing matcher: `/api/*/public/**`, `/.well-known/**`, `/fallback/**`, and configured public webhook/desktop routes. This includes `POST /api/users/public/auth/token`; JWKS is public through `/.well-known/**`. |
| `PLATFORM` (`*`) | `/api/users/platform/**`, `/api/notifications/admin/**`, `/api/llm/admin/**`, `/api/llm/v1/help/manuals[/**]` (the help chat under `/api/llm/v1/help/chat/**` stays `SERVICE_TENANT`), `/api/backoffice/audit/**`, `POST /api/backoffice/platform/organizations/{organizationId}/summary-exports`, `GET …/summary-exports/{jobId}` and `GET …/summary-exports/{jobId}/download` (the rest of `/api/backoffice/reports/exports/**` stays `SERVICE_TENANT`), `/api/users/me[/**]`, `/api/users/auth/**`, `/api/users/permissions/catalogue`, `/api/users/packs[/**]`, `/api/users/access/**`, `/api/users/admin/legal/**`. |
| `SERVICE_INTERNAL` (`*`) | `/api/llm/internal/**`. |
| `SERVICE_ORGLESS` (`*`) | `/api/users/internal/authz/**`, `/api/practical-challenge/assessment/**`. |
| `SERVICE_ORGLESS` (`GET`) | `/api/backoffice/parameters`, `/api/backoffice/parameters/{key}`, `/api/backoffice/parameters/definitions`, `/api/backoffice/parameters/definitions/{key}`, `/api/backoffice/parameters/capabilities`, `/api/backoffice/parameters/course-defaults`, `/api/backoffice/parameters/course-defaults/{key}`. |
| `SERVICE_TENANT` (`GET`) | `/api/backoffice/parameters/course-defaults/effective` (more specific than the `{key}` orgless pattern). |
| `SERVICE_TENANT` (`*`) | `/api/*/**`, including all non-GET parameter methods and paths outside the orgless declarations. |

Actuator health and Prometheus stay on the configured management port and do
not pass through dynamic service routes. Adding a service to the documentation
dropdown does not change the gateway allowlist or these route classes.

### Assessment Git and staged SSE transports

The gateway adds two stable Java routes only when the exact
`practical-challenge-service` service id is in `gateway.routing.allowlist`:

| Profile | Path | Upstream | Policy |
|---|---|---|---|
| Git Smart HTTP | `/api/practical-challenge/assessment/git/**` | `lb://practical-challenge-service` | Private; 50 concurrent transfers by default; 300 s response-header timeout (minimum configurable value 180 s) and 300 s response-body idle window. |
| Future AI/SSE | `gateway.assessment-transport.sse-path` | `lb://practical-challenge-service` | Disabled by default; requires a configured private path to enable; 50 independent concurrent streams, 300 s response-header timeout and 300 s response-body idle window. |

Both routes preserve the full path and query, `Content-Type`, request body,
`Authorization`, and `X-Assessment-Contract`. They stream request and response
bodies without aggregation, have no retry, circuit breaker or cache, and always
use the stable lane even while variants are enabled. The 300 s response idle
window resets for each emitted body chunk or SSE heartbeat. A total deadline
from admission through response completion limits Git transfers to 30 minutes
and SSE transfers to 60 minutes by default, regardless of chunk activity.
Expiry cancels the transfer and releases its semaphore permit. Revocation is
checked once at admission; there are no per-chunk Redis reads. A failure after headers have been sent closes the
stream because an already committed response cannot be replaced by a problem
document.

Special-route saturation returns `503` with `Retry-After` and
`https://tpi.utn.frc/errors/service-overloaded`. A gateway-observed missing
instance or connection refusal returns `503` with
`Retry-After` and
`https://tpi.utn.frc/errors/gateway-upstream-unavailable`. Upstream HTTP status
codes, including service-owned `413` and `503` responses, pass through intact.
Header, gateway idle and total deadlines use the existing gateway timeout
mapping (`504`, `unexpected-error`) before commitment; after commitment they
close the stream. Idle detection measures intervals between emitted buffers,
so client backpressure can also consume the idle window. This is a known
limitation; configure idle windows generously for slow clients.

For all practical-challenge routes, outbound `X-Forwarded-For` contains one
verified caller address. The resolver uses `X-Real-IP` only behind a configured
trusted proxy; otherwise it uses the direct peer. Its fallback walks
`X-Forwarded-For` from the right and skips trusted proxy hops. This preserves
the existing proxy trust rule and discards client-controlled earlier values.
`X-Assessment-Contract` passes through unchanged. `X-Request-Id` is preserved
only when it meets the existing safe syntax; absent or malformed values are
generated again.

Enabling SSE with a blank path, a public path, or an Ant pattern overlapping
Git fails at startup. The first path segment after
`/api/practical-challenge/assessment/` must not match `git`; broad patterns such
as `/**`, `g*/**`, and `**/ai/**` are rejected. A configured SSE path with the
flag off is authenticated and then returns 404 without contacting the service.
The path has no default because the LLM endpoint is not agreed yet.

These gateway routes do not add the compose allowlist entry. Follow-ups owned
outside this repository include the nginx Git location and request body limit,
the `GATEWAY_ALLOWLIST` deployment change, shared/distributed pairing rate
limiting, sidecar-local outage signaling, device proof, scope/client catalog,
Redis revocation and the eventual LLM SSE endpoint. The route reports only
whether the gateway can reach practical-challenge; it cannot observe a sidecar
failure that prevents a request from reaching the gateway.

---

## 4. Getting your service registered and routed

Six steps, in order. Nothing here needs a change in the gateway's code.

**1 · Name.** `spring.application.name = {your}-service`. The same string is
your Eureka service id, your allowlist entry, your `aud` in a service token,
your `X-Service-Id`, and the source of your public path. Pick it once.

**2 · Register in Eureka.**

```yaml
eureka:
  client:
    service-url:
      defaultZone: ${EUREKA_URL:http://eureka:8761/eureka/}
    register-with-eureka: true
    fetch-registry: false        # only the gateway needs true
    healthcheck:
      enabled: true              # publishes readiness, not just the heartbeat
  instance:
    prefer-ip-address: true
```

`healthcheck.enabled: true` is what keeps a half-started instance out of the
load balancer. Without it Eureka marks UP on the heartbeat alone, which says
"the process is alive", not "it can serve".

**3 · Network.** `expose:`, never `ports:`, on the external `tpi-platform`
network. Running from the IDE instead, Eureka is at `http://localhost:8761/eureka/`.

**4 · Readiness.** `GET /actuator/health/readiness` must answer on the
management port.

**5 · Ask for the allowlist entry**, with the exact service id. In practice this
is one environment variable on the gateway's container:

```
GATEWAY_ALLOWLIST=users-service,cursos-service
```

It replaces the whole list and requires a gateway restart — never hot.

**6 · (Optional) Add your spec to the docs dropdown**, one line in
`springdoc.swagger-ui.urls` pointing at `/api/{name}/public/v3/api-docs`. Being
in the dropdown does **not** expose the API; that is still the allowlist.

---

## 5. Headers the gateway injects

### The eleven stripped headers

`X-Principal-Type`, `X-User-Id`, `X-User-Roles`, `X-Session-Id`, `X-Service-Id`,
`X-Service-Scopes`, `X-Attempt-Id`, `X-Assessment-Scopes`,
`X-Organization-Id`, `X-Delegated-User`, `on_behalf_of`.

`IdentityPropagationFilter` does two things, in this order, and the order is the
contract:

1. **Strips all eleven**, wherever they came from, on **every** request — public
   routes included.
2. **Injects** values derived only from the validated `Jwt`. Never a value
   copied from the incoming request.

| Header | Person token (`type: user`) | Service token (`type: service`) | Assessment token (`type: assessment`) |
|---|---|---|---|
| `X-Principal-Type` | `user` | `service` | `assessment` |
| `X-User-Id` | the `sub` (UUID) | — | — |
| `X-User-Roles` | `roles`, comma-separated, no spaces | — | — |
| `X-Session-Id` | the `sid` claim: the session that made the request | — | — |
| `X-Service-Id` | — | the `sub` (client id) | — |
| `X-Service-Scopes` | — | roles first (`MS`), then scopes, comma-separated | — |
| `X-Attempt-Id` | — | — | the canonical `aid` UUID |
| `X-Assessment-Scopes` | — | — | assessment scopes, comma-separated |
| `X-Organization-Id` | the `org_id` claim, when present | — | — |
| `X-Delegated-User` | — | the signed `on_behalf_of` claim, when present | — |

Format (`DEC-05`): comma with no space, no empty values, no duplicates, no
trailing comma, stable order.

On an anonymous request (a public route with no token) the eleven are stripped and
**none** is injected. A destination that sees no `X-Principal-Type` did not
receive an identity — treat it as anonymous, or reject with
`401 not-authenticated` if the route needs one.

`X-Delegated-User` and raw `on_behalf_of` are never accepted from an incoming
request. The gateway strips both on every route, including public routes, then
creates `X-Delegated-User` only for a private request with a validated service
token whose signed `on_behalf_of` claim names the actor. It never forwards that
claim as a raw header. A public route does not propagate the claim, even if a
service token is supplied. This identifies the actor for the destination; it
does not grant that actor's permissions. The destination still checks its
service scope and the actor's permission when the action is attributed to that
person. Support access grants remain owned by Users.

### Trace headers

| Header | Behaviour |
|---|---|
| `X-Request-Id` | Preserved if it matches `[A-Za-z0-9._:-]{1,128}`, otherwise regenerated as a UUID. Echoed back in the **response**. |
| `traceparent` | Preserved if it is strict W3C (`00-{32 hex}-{16 hex}-0[01]`) and both IDs are non-zero, otherwise generated. **Not** stripped — overwriting a valid value would split the trace at the edge. |

Both are untrusted input: anything malformed is discarded and regenerated, which
is what stops log-line injection. The `traceId` that travels downstream is the
one inside `traceparent`, and it is the one in the MDC.

### `Authorization`

Forwarded as is; the gateway does not touch it. Person tokens use the cookie;
service and assessment tokens use the header.

### `on_behalf_of`

The gateway keeps the audit log (`ON_BEHALF_OF service=… actor=… path=…`) and,
for private service-token requests, copies the signed claim into
`X-Delegated-User`. Both incoming `X-Delegated-User` and raw `on_behalf_of`
headers are stripped in every capitalization and are never forwarded. Public
routes strip both headers and do not create `X-Delegated-User`.

---

## 6. What the gateway expects in a token

Keys come from the JWKS of users-service (`JWKS_URI`), RS256.

**Always validated**, in the decoder, with no flag: signature, `exp`/`nbf`, and
`iss == gateway.jwt.expected-issuer` (`users-service`).

**Person token** — must arrive in the `fu_at` cookie. Arriving in the
`Authorization` header it is rejected (`person-via-header`).

| Claim | Requirement |
|---|---|
| `type` | `user` |
| `sub` | non-blank |
| `roles` | non-empty |
| `sid` | required — checked against `session:{sub}:{sid}` in Redis |
| `est` | required — `ACTIVE`, or the request is gated |
| `pwd` | required boolean — `true` gates the request |
| `onb` | required boolean — `true` gates the request |
| `org_id` | required for organization routes; omitted only by platform accounts, which may use `/api/users/me` and `/api/users/platform/**` |

`est`, `pwd` and `onb` are mandatory (`DEC-44`): a missing one is a 401, and the
log names which one.

**Service token** — must arrive in the `Authorization: Bearer` header. Arriving
in a cookie it is rejected (`service-via-cookie`).

| Claim | Requirement |
|---|---|
| `type` | `service` |
| `sub` | non-blank — the client id |
| `roles` | must contain `MS` |
| `aud` | must contain the resolved destination service id, or 403 `invalid-audience` |
| `scope` | space- or comma-separated; forwarded in `X-Service-Scopes`; `/api/users/internal/authz/**` requires `users.authz.read`; `/api/llm/internal/**` scopes are enforced by LLM |

**Assessment token** — uses the same RS256 keys and JWKS as the other principals
and must arrive in `Authorization: Bearer`. A cookie-only assessment token is
rejected. It does not need `roles`, session, account-state or `on_behalf_of`
claims; roles are ignored even if present.

| Claim | Requirement |
|---|---|
| `type` | `assessment` |
| `sub` | non-blank student identifier; never propagated as person identity |
| `aid` | canonical lowercase UUID, used as `assessment:<aid>` Redis key |
| `scope` | values from `assessment.ingest`, `assessment.git`, `assessment.ai`, `assessment.submit` |
| `aud` | one nonblank string destination service id; it must match the resolved route destination |
| `jti`, `iat`, `exp` | required; `exp` must be after `iat` and is independently checked by JWT validation |

The gateway does not authorize a scope against a path. It checks the allowed
assessment scope values as token shape and propagates them; the destination
enforces scope permissions and attempt eligibility.

### What the gateway does NOT do

- **It does not authorize by role.** Zero `hasRole`/`hasAuthority`: everything
  private is `authenticated()` and nothing more. `@PreAuthorize` lives in your
  service.
- It does not rewrite paths or authorize scopes against paths or business
  rules. Assessment scope values are shape-checked against their closed set;
  destination services enforce permissions and attempt eligibility.
- It does not parse business payloads.

The account-state gate is not an exception to the role rule: account state is
"whether you can act", not "who you are allowed to be". An account that is not
enabled can only reach `gateway.account-gate.exempt-prefixes` and
`/api/*/public/**` — so if a request reaches your service, that person is
enabled and you never have to handle account states.

---

## 7. Error contract

Every rejection the gateway writes goes through `ProblemWriter` — RFC 9457
`application/problem+json`, one shape for the whole platform. A filter writing
its own body is a bug. The stable `code` of each rejection, its `params` and
the codes shared with users-service are catalogued in
[`ERROR-CODES.md`](ERROR-CODES.md); `code` is what clients should switch on.

```jsonc
{
  "type": "https://tpi.utn.frc/errors/session-closed",
  "title": "Session closed",
  "status": 401,
  "detail": "The session is no longer active. Sign in again.",
  "instance": "/api/users/me",      // the path the CLIENT asked for
  "request_id": "...",              // when present
  "code": "USERS_SESSION_CLOSED",   // stable code, see ERROR-CODES.md
  "params": {},                     // camelCase keys, e.g. retryAfterSeconds
  "errors": [],
  "timestamp": "2026-10-19T12:34:56Z"
}
```

Extension members are **snake_case** on the wire (`request_id`,
`account_status`) — the same convention users-service follows. Internal names
(Java fields, MDC/log keys, header names) stay camelCase; only the wire keys
change. The RFC 9457 members (`type`, `title`, `status`, `detail`, `instance`)
are single words and keep their spec names.

| `type` | HTTP | Raised by | Meaning |
|---|---|---|---|
| `not-authenticated` | 401 | Security / `PrivateRouteGuard` / `AccountStateGuard` / `OrganizationServiceGuard` | No valid identity, a malformed token, or a blank `org_id` claim on an organization route. |
| `session-closed` | 401 | `SessionGuard` / `OrganizationServiceGuard` | No session in Redis for that `sid`, or the token belongs to a suspended organization. |
| `assessment-revoked` | 401 | `AssessmentRevocationGuard` | The `assessment:<aid>` key is absent; the attempt is revoked or was never issued. |
| `agent-revoked` | 401 | `AgentRevocationGuard` | The `agent:<pat_id>` key is absent; the agent token was revoked or expired. A Redis failure is 503 (fail closed). |
| `agent-token-expired` | 401 | Security entry point / `AgentRevocationGuard` | The agent JWT is past its `exp` (10 min lifetime): the client must exchange its PAT again. Distinct from `agent-revoked`, which means the PAT itself is no longer active. |
| `pending-account` | 403 | `AccountStateGuard` | Account not `ACTIVE`; carries `account_status`. |
| `password-change-required` | 403 | `AccountStateGuard` | `pwd: true`. |
| `onboarding-pending` | 403 | `AccountStateGuard` | `onb: true`. |
| `invalid-audience` | 403 | `ServiceAudienceFilter` | Service token used against another destination. |
| `access-denied` | 403 | `InternalAuthzRouteGuard` / error handler | The caller is not a service token with `users.authz.read` on the internal permissions route. |
| `route-not-found` | 404 | error handler / fallback / `OrganizationServiceGuard` | Path outside the allowlist, a direct call to `/fallback/**`, a platform person token without `org_id` on an organization route, or a disabled organization service. |
| `method-not-allowed` | 405 | error handler | |
| `too-many-attempts` | 429 | `RateLimitFilter` | Carries `Retry-After`. |
| `unexpected-error` | 500 | `GatewayErrorHandler` | Anything that escapes the pipeline. The stack trace goes to the log, never to the body. |
| `service-unavailable` | 503 | `SessionGuard` / `OrganizationServiceGuard` / `AssessmentRevocationGuard` / `BulkheadFilter` / fallback | Redis or a down destination. Carries `Retry-After` — **retry, never send to login**. The breaker fallback also sends `params.outcomeUnknown`. |
| `service-overloaded` | 503 | assessment transport admission | The dedicated Git or SSE lane is full. Carries `Retry-After`; distinct from an unreachable service. |
| `gateway-upstream-unavailable` | 503 | assessment transport lifecycle | The gateway could not reach practical-challenge before response headers. Carries `Retry-After`; upstream HTTP errors are passed through. |

Assessment tokens with a missing or malformed required claim, cookie channel,
or wrong audience return 401 `not-authenticated`. Service-token audience
mismatch remains 403 `invalid-audience`.

Four things worth knowing:

- An exception's own message is **never** copied into the body. Only the `type`
  and a fixed, sanitized `detail`.
- **A client that hung up produces no response and no `ERROR`.** A browser
  navigating away mid-request or a dropped mobile connection is routine under
  load, not a gateway failure: it is logged at `DEBUG` as `CLIENT_DISCONNECTED`
  and nothing is written, because there is nobody left to answer. The check is
  the framework's own (`DisconnectedClientHelper`), the same one WebFlux uses
  for its `DisconnectedClient` category. So an `UNEXPECTED_ERROR` in the log
  always means a real failure — that is what makes it worth alerting on.
- `instance` is the path the client asked for, not the one being served. When
  the breaker forwards to `/fallback/servicio`, the client still sees its own
  path.
- A nonexistent route gives `404 route-not-found` **only with a valid token**.
  Without one it is `401`, because the Security chain runs before routing and
  does not yet know the route does not exist.

---

## 8. Configuration reference

Everything below is read at startup. Nothing is hot-reloadable.

### Required

The prod profile requires more; see [section 11](#11-production-profile).

| Variable | Notes |
|---|---|
| `JWKS_URI` | **No default, on purpose.** Missing → the service does not start and names the placeholder. A default would boot the gateway pointing at the wrong JWKS and answer 401 to everything. |

### Routing and identity

| Variable | Property | Default |
|---|---|---|
| `GATEWAY_ALLOWLIST` | `gateway.routing.allowlist` | `users-service` |
| — | `gateway.routing.service-id-suffix` | `-service` |
| — | `gateway.routing.path-prefix` | `/api` |
| — | `gateway.jwt.expected-issuer` | `users-service` |
| `GATEWAY_ACCOUNT_EXEMPT` | `gateway.account-gate.exempt-prefixes` | `/api/users/**` |

`gateway.identity.reserved-headers` lists all eleven stripped headers. The list
is the anti-spoofing contract.

### Organization service matrix

| Variable | Property | Default |
|---|---|---|
| `GATEWAY_ORGANIZATIONS_DEFAULTENABLEDSERVICES` | `gateway.organizations.default-enabled-services` | Explicit list of registered service segments for active organizations without a matrix entry |
| — | `gateway.organizations.enabled-services` | empty; one entry per organization, keyed by organization UUID |

The gateway knows no organization in particular: there is no TUP id, no slug
and no implicit entry. The keys of `enabled-services` are organization UUIDs
(matching the signed `org_id` claim, compared case-insensitively); any other
key fails the startup. Compose renders one entry per registry organization,
TUP included. A value of `"*"` enables every allowlisted service segment;
otherwise list the public path segments, such as `users` or `course`.
`default-enabled-services` applies only when the organization id has no
explicit entry. Its configured default is an explicit list of registered
segments, not a wildcard; future services remain closed until added. An
explicit empty matrix entry disables all service segments for that organization.
Every request still requires a Redis status of
`ACTIVE`; `SUSPENDED` returns 401 and a missing or unavailable status returns
503. For example:

```yaml
gateway:
  organizations:
    default-enabled-services: [users, notifications, course, llm, theoretical-challenge, accounting, sandbox, practical-challenge, engine-challenge, roadmap, backoffice, market, community]
    enabled-services:
      11111111-1111-4111-8111-111111111111: ["*"]
      7d4553b2-4d85-4eec-88cc-c73c203e912a: [users, course]
      22222222-2222-4222-8222-222222222222: []
```

Set `GATEWAY_ORGANIZATIONS_DEFAULTENABLEDSERVICES` to a deliberate list when an
environment needs a different default. Use `*` only when that environment
deliberately chooses to open every allowlisted service to active organizations
without an explicit entry. For an organization with a different policy, add its
UUID to `enabled-services` with the allowed path segments.

### Organization status

| Variable | Property | Default |
|---|---|---|
| `GATEWAY_ORGANIZATION_STATE_CACHE_TTL` | `gateway.organization-state-cache.ttl` | `3s` |
| `GATEWAY_ORGANIZATION_STATE_CACHE_MAX_SIZE` | `gateway.organization-state-cache.max-size` | `10000` |

The gateway expects the Users-side status publisher to write
`organization:{uuid}:status` as `ACTIVE` or `SUSPENDED`, with no expiry. It
reads the key only and caches resolved values in a size-bounded Caffeine cache
for the configured TTL. Redis errors, missing keys, and unknown values are not
cached. An unavailable status fails closed with 503 and `Retry-After: 5`.

The internal permissions route is `GET
/api/users/internal/authz/users/{id}/permissions`, routed to Users with its full
path intact. Only a service token with `users.authz.read` and `aud=users-service`
can reach it through the gateway.

### Session

| Variable | Property | Default |
|---|---|---|
| `REDIS_HOST` / `REDIS_PORT` | `spring.data.redis.*` | `localhost` / `6379` |
| — | `spring.data.redis.timeout` | `500ms` |
| — | `gateway.session-cache.ttl` | `3s` |
| — | `gateway.session-cache.max-size` | `10000` |

The Redis timeout is not cosmetic: with Lettuce's 60s default, a Redis that goes
mute instead of refusing connections hangs every authenticated request for a
minute instead of answering 503 in half a second.

### Assessment revocation

| Variable | Property | Default |
|---|---|---|
| `GATEWAY_ASSESSMENT_READ_TIMEOUT` | `gateway.assessment.read-timeout` | `2s` |
| `GATEWAY_ASSESSMENT_RETRY_AFTER` | `gateway.assessment.retry-after` | `5s` |

Each private assessment request performs one uncached reactive `GET` for
`assessment:<aid>`. Any present value means the attempt is active; the gateway
does not parse the stored value or write/delete the key. An absent key returns
401 `assessment-revoked`; Redis errors and timeouts return 503
`service-unavailable` with `Retry-After`. This state is not shared with the
three-second session cache.

### Rate limit

| Variable | Default |
|---|---|
| `RATE_LIMIT_AUTH_CAPACITY` / `RATE_LIMIT_AUTH_REFILL` | `600` / `600` per minute, keyed by IP, on `/api/users/public/auth/**` |
| `RATE_LIMIT_REGISTRATION_CAPACITY` / `RATE_LIMIT_REGISTRATION_REFILL` | `10` / `10` per minute, keyed by IP, on `/api/users/public/registration/**` |
| `RATE_LIMIT_INVITATIONS_STRICT_CAPACITY` / `RATE_LIMIT_INVITATIONS_STRICT_REFILL` | `10` / `10` per minute, keyed by IP, separately on invitation `register`, `resend-otp`, `avatar-upload` and `verify-otp` |
| `RATE_LIMIT_INVITATIONS_RELAXED_CAPACITY` / `RATE_LIMIT_INVITATIONS_RELAXED_REFILL` | `30` / `30` per minute, keyed by IP, separately on invitation `peek` and `redeem` |
| `RATE_LIMIT_MAIL_BOUNCE_CAPACITY` / `RATE_LIMIT_MAIL_BOUNCE_REFILL` | `600` / `600` per minute, keyed by IP, on `/api/notifications/mailing/bounces` |
| `GATEWAY_TRUSTED_PROXIES` | `172.16.0.0/12,127.0.0.1/32` |

Only the routes listed in `expensive-routes` are limited; everything else is a
no-op. A route configured with a threshold of `0` **fails at startup**.

The six invitation paths are `/api/users/public/invitations/{endpoint}`. Staff
invitation `register`, `verify-otp` and `resend-otp` use the same strict tier;
`peek` uses the relaxed tier under `/api/users/public/staff-invitations/`. Each
endpoint has its own token bucket per IP; exhausting `register` does not spend
the budget for `verify-otp`, `peek` or `redeem`. The strict defaults match
registration, while the relaxed defaults allow more classroom traffic behind a
shared NAT. Capacity is the initial burst budget and refill restores tokens
continuously at the configured per-minute rate. Exhaustion returns `429` with
`Retry-After` and the shared `too-many-attempts` ProblemDetails type. These
buckets are local to each gateway instance; per-token and per-email limits
remain in users-service. The filter uses the first matching entry, so keep the
specific invitation entries before any future wildcard entry.

`trusted-proxies` cannot be empty behind nginx: without it the gateway ignores
`X-Forwarded-For` and buckets everyone under nginx's IP — one script hammering
`/auth` would lock out every login. The match is a real bit-level CIDR
comparison, so `/12`, `/22` and IPv6 all behave.

### Resilience

| Variable | Property | Default |
|---|---|---|
| `BULKHEAD_ENABLED` | `gateway.bulkhead.enabled` | `true` |
| `BULKHEAD_MAX_CONCURRENT` | `gateway.bulkhead.max-concurrent-calls` | `64` per destination |
| — | `spring.cloud.circuitbreaker.bulkhead.resilience4j.enabled` | `false`: the circuit-breaker starter has its own hidden bulkhead (25 concurrent calls per breaker, counted as breaker failures); `BULKHEAD_MAX_CONCURRENT` is the only concurrency limit |
| — | `gateway.bulkhead.max-wait` | `0ms` (reject immediately) |
| `GATEWAY_BREAKER_WINDOW` | sliding window size | `20` |
| `GATEWAY_BREAKER_THRESHOLD` | failure rate % | `50` |
| `GATEWAY_BREAKER_WAIT` | wait in open state | `10s` |
| `GATEWAY_BREAKER_HALF_OPEN` | calls in half-open | `3` |
| `GATEWAY_TIMEOUT` | time limiter | `3s` |
| `GATEWAY_COURSE_TIMEOUT` | time limiter of `course-service` only (`resilience4j.timelimiter.configs.course-service`) | `GATEWAY_TIMEOUT` if set, else `10s` |
| `GATEWAY_PRACTICAL_TIMEOUT` | time limiter of `practical-challenge-service` only (`resilience4j.timelimiter.configs.practical-challenge-service`) | `28s` (does not inherit `GATEWAY_TIMEOUT`) |
| `GATEWAY_THEORETICAL_TIMEOUT` | time limiter of `theoretical-challenge-service` only (`resilience4j.timelimiter.configs.theoretical-challenge-service`) | `GATEWAY_TIMEOUT` if set, else `10s` |
| `GATEWAY_ENGINE_TIMEOUT` | time limiter of `engine-challenge-service` only (`resilience4j.timelimiter.configs.engine-challenge-service`) | `GATEWAY_TIMEOUT` if set, else `10s` |
| `GATEWAY_ASSETS_TIMEOUT` | `/api/users/public/assets/**` response-header timeout | `30s` |
| `GATEWAY_WS_ROUTE_ENABLED` | `gateway.resilience.ws-route-enabled` | `false` |
| `GATEWAY_WS_TIMEOUT` | `gateway.resilience.ws-timeout`, chat WebSocket breaker time limiter | `1h` |
| `GATEWAY_WS_MAX_CONCURRENT` | `gateway.bulkhead.ws-max-concurrent-calls`, chat WebSocket bulkhead lane | `200` |
| `GATEWAY_BULKHEAD_RETRY_AFTER` | `Retry-After` on 503 | `5s` |
| `GATEWAY_FALLBACK_RETRY_AFTER` | `Retry-After` on 503 | `10s` |
| `MCP_SERVICE_URL` | `gateway.static-services.urls.mcp-service`: fixed base URL of the MCP (for example `http://mcp-service.<tailnet>:8104`). The route stays `lb://mcp-service`; only the instance lookup is fixed and Eureka is NOT consulted for that serviceId, so the MCP needs no registration. Invalid values stop the startup. | blank (discovery) |
| `GATEWAY_POOL_MAX_IDLE_TIME` | `spring.cloud.gateway.server.webflux.httpclient.pool.max-idle-time`, idle time before a pooled upstream connection is closed (keep it below the upstream keep-alive) | `20s` |
| `GATEWAY_POOL_MAX_LIFE_TIME` | `...httpclient.pool.max-life-time`, maximum age of a pooled connection | `5m` |
| `GATEWAY_POOL_EVICTION_INTERVAL` | `...httpclient.pool.eviction-interval`, background eviction period | `10s` |
| `GATEWAY_UPSTREAM_RETRY_ENABLED` | `gateway.upstream-retry.enabled`, one retry of a GET/HEAD that hits a dead pooled connection (`StaleConnectionRetryFilter`, inside the breaker) | `true` |

### Assessment transport

Every assessment transport setting is configurable at startup. The two
concurrency limits are per gateway process and independent of each other and
the ordinary bulkhead.

| Variable | Property | Default |
|---|---|---|
| `GATEWAY_ASSESSMENT_GIT_MAX_CONCURRENT` | `gateway.assessment-transport.git-max-concurrent` | `50` |
| `GATEWAY_ASSESSMENT_GIT_HEADER_TIMEOUT` | `gateway.assessment-transport.git-header-timeout` | `300s` (minimum `180s`) |
| `GATEWAY_ASSESSMENT_GIT_RESPONSE_IDLE_TIMEOUT` | `gateway.assessment-transport.git-response-idle-timeout` | `300s` |
| `GATEWAY_ASSESSMENT_GIT_MAX_DURATION` | `gateway.assessment-transport.git-max-duration` | `30m` |
| `GATEWAY_ASSESSMENT_GIT_CONNECT_TIMEOUT` | `gateway.assessment-transport.git-connect-timeout` | `5s` |
| `GATEWAY_ASSESSMENT_SSE_ENABLED` | `gateway.assessment-transport.sse-enabled` | `false` |
| `GATEWAY_ASSESSMENT_SSE_PATH` | `gateway.assessment-transport.sse-path` | empty; no route is created |
| `GATEWAY_ASSESSMENT_SSE_MAX_CONCURRENT` | `gateway.assessment-transport.sse-max-concurrent` | `50` |
| `GATEWAY_ASSESSMENT_SSE_HEADER_TIMEOUT` | `gateway.assessment-transport.sse-header-timeout` | `300s` |
| `GATEWAY_ASSESSMENT_SSE_RESPONSE_IDLE_TIMEOUT` | `gateway.assessment-transport.sse-response-idle-timeout` | `300s` |
| `GATEWAY_ASSESSMENT_SSE_MAX_DURATION` | `gateway.assessment-transport.sse-max-duration` | `60m` |
| `GATEWAY_ASSESSMENT_SSE_CONNECT_TIMEOUT` | `gateway.assessment-transport.sse-connect-timeout` | `5s` |
| `GATEWAY_ASSESSMENT_OVERLOAD_RETRY_AFTER` | `gateway.assessment-transport.overload-retry-after` | `5s` |
| `GATEWAY_ASSESSMENT_UNAVAILABLE_RETRY_AFTER` | `gateway.assessment-transport.unavailable-retry-after` | `10s` |

The Git header timeout cannot be reduced below 180 seconds. The response idle
timeouts reset on each streamed response chunk and do not set an absolute
response duration. The separate `git-max-duration` and `sse-max-duration`
deadlines bound total transfer lifetime; each must be positive and at least
as long as that profile's header and response idle timeouts. Invalid values
fail startup with the conflicting property names. SSE requires a private path under
`/api/practical-challenge/assessment/`; that exact endpoint is intentionally
unset until the LLM team agrees it.

Transport idle and total deadlines return **504** with the current
`unexpected-error` problem type before response commitment, rather than the
503 `gateway-upstream-unavailable` used for upstream outages. Once response
headers are committed, the gateway terminates the stream instead of replacing
its status or body. Frontend and practical-challenge clients should distinguish
these cases when deciding whether to retry.

Assessment revocation is read **only at admission**. A transfer admitted before
revocation can continue until completion, cancellation, an upstream failure, or
its idle/total deadline: at most **30 minutes for Git / 60 minutes for SSE** by
default. There is no periodic revocation re-check. The idle deadline also counts
time spent waiting for client demand (backpressure); a dedicated deadline problem
type and an upstream activity clock remain follow-ups.

The breaker is **per destination**: `AllowlistRouteLocator` adds one to each
route with `name=serviceId` (the static `jwks` route declares
`name: users-service`, the same destination). A Cursos outage does not open the
circuit for login. Public assets have the separate `users-service-assets`
breaker (30 s); ordinary Users and JWKS keep `users-service` (3 s). The
`TimeLimiter` is per breaker too. `gateway.resilience.assets-timeout` bounds
time to response headers only; it does not bound total download time or a
stalled asset body. The property name is unchanged.

`/api/users/public/assets/**` has a specific route that keeps the same
`users-service` breaker and applies `GATEWAY_ASSETS_TIMEOUT` (default `30s`)
until response headers arrive. Other users-service routes keep
`GATEWAY_TIMEOUT` (default `3s`) through their route-local deadline. Both
timeouts complete the routed publisher after the downstream response headers
arrive; `NettyWriteResponseFilter` writes the response body afterwards, so a
stalled body is not bounded by either timeout. The asset deadline must be at
least the default deadline, enforced at startup. The asset route remains
covered by the shared anonymous `/api/*/public/**` rule, and response headers
are passed through.

The assets route intentionally bypasses the variant lane. Public,
content-addressed asset bytes are variant-independent, so a valid
`X-Tpi-Variant` header is stripped and the request uses the stable lane.

The chat WebSocket is opt-in with `GATEWAY_WS_ROUTE_ENABLED` (default
`false`). With the flag on and `notifications-service` in the allowlist,
`AllowlistRouteLocator` adds `allowlist-notifications-service-chat-ws` (order
`-3`, before the assets `-2`, variant `-1` and stable `0` routes) for exactly
`Path=/api/notifications/chat/ws`, `uri=lb://notifications-service`. It keeps
every global filter (session guards, identity propagation, rate limit and
bulkhead), but uses its own breaker `notifications-service.ws` with
`GATEWAY_WS_TIMEOUT` (default `1h`) instead of the 3 s `GATEWAY_TIMEOUT`, and
its own bulkhead lane `notifications-service.ws` with
`GATEWAY_WS_MAX_CONCURRENT` (default `200`) instead of the shared
`BULKHEAD_MAX_CONCURRENT`. A WebSocket's `chain.filter` publisher completes
only when the socket closes, so the 3 s time limiter would otherwise cut every
chat connection. With the flag off no route, breaker or bulkhead key is
generated, so the route table is unchanged. The `/stream` SSE endpoints and the
`Retry` default filter are untouched.

Actual execution order: retry → circuit breaker (route filters, order 1) →
rate limit (`GlobalFilter` @ 80) → bulkhead (@ 90) → backend. SCG sorts route
filters and `GlobalFilter`s in one list, so the manifest's reading (rate limit
outermost) is not what runs. Each layer still covers a different failure. The
breaker needs
`statusCodes: 500,502,503,504`: without it a backend 500 is not an exception in
the reactive chain and the breaker never opens. Retry is **GET only** — retrying
a `POST /registration` duplicates a signup.

### Infrastructure

| Variable | Default |
|---|---|
| `EUREKA_URL` | `http://localhost:8761/eureka/` |
| `SERVER_PORT` | `8080` |
| `MANAGEMENT_PORT` | `8081` |
| `OPENAPI_ENABLED` | `true` |

Values in `application.yml` must stay **ASCII**: a non-ASCII value comes back
mojibake even though the file is valid UTF-8. The same character in a `.java` is
fine — the YAML loader is what fails to decode it.

---

## 9. Observability and diagnosis

- **Log pattern:** `%5p [appName,traceId,spanId,requestId]`, on every line, with
  no filter logging the ids by hand. `spring.reactor.context-propagation: auto`
  is what carries them across Reactor's thread hops.
- **Sampling is 1.0.** At the default 10% nine out of ten requests come out with
  no `traceId`.
- **Never logged:** bodies, tokens, `Authorization`, client secrets.
- **Metrics:** `/actuator/prometheus` on the management port.
- **API reference for the whole subsystem:** `http://localhost:3000/api/docs/ui`.

### Is my service routed?

Ask the door, with the stack up:

```bash
curl -s http://localhost:8761/eureka/apps | grep -o '<name>[^<]*</name>'
curl -s -o /dev/null -w '%{http_code}\n' http://localhost:3000/api/cursos/anything
#   404 -> not on the allowlist
#   503 -> on the allowlist, no UP instances
#   401 -> routed (no token, which is expected)
```

---

## 10. Session keys and two windows worth knowing about

**The session key is a contract with users-service.** The gateway reads
`session:{userId}:{sid}`, which users-service writes at login and deletes on
logout, remote close, password change, deactivation and role change. Both sides
build it by string concatenation (`RedisSessionRepository` here,
`RedisTokenStore` there), so changing the separator or adding a hash tag on
one side alone makes every request answer `401 session-closed`. Change it in
both repositories in the same release.

**There is no legacy session fallback.** The gateway only accepts
`session:{userId}:{sid}`. A user-only `session:{userId}` key never validates a
token; organization-less platform sessions remain valid when Users writes the
new per-session key.

**Session state is cached for 3 seconds.** A revoked token survives that long
(a session closed remotely from the active-sessions screen can still pass each
gateway instance for up to 3 s), and a freshly issued one can be rejected inside
the same window. The cache
exists because the gateway is fail-closed: without it, a brief Redis hiccup
takes the whole platform down. The "unavailable" state is deliberately **not**
cached — caching a Redis failure turns a hiccup into a guaranteed three-second
outage. The "absent" state **is** cached: a request that arrives before
users-service has written a new session key is rejected for up to 3 seconds,
even once the key exists. The cache is also keyed per session now
(`userId:sid`), so `gateway.session-cache.max-size` bounds sessions, not
users: it covers fewer users than it did with one entry per user.

**Redis failure is 503, not 401.** Telling somebody whose session is perfectly
fine that it expired, because Redis went down, sends them to re-login for
nothing. Absent key and unreachable Redis are different states and stay
different all the way to the response.

**Assessment revocation uses a separate key and no cache.** For each assessment
request the gateway reads `assessment:<aid>` once. A present key means active,
regardless of its value; Redis TTL is the issuer's expiry backstop and the JWT
`exp` independently limits that token. An absent key is 401
`assessment-revoked`; a Redis read failure or timeout is 503
`service-unavailable` with `Retry-After`. The gateway only reads these keys and
never writes or deletes them.

### Release 2.1.0 contract and deployment notes

`session-superseded` and `Decision.SUPERSEDED` have been removed. A second login
keeps the first session active; closing a session returns `session-closed`.
Frontend clients that branched on the old problem type must be checked and
updated for the new contract.

Assessment principals receive only `X-Principal-Type`, `X-Attempt-Id` and
`X-Assessment-Scopes` as identity headers. They receive no `X-User-Id`; the
downstream service resolves the student from `X-Attempt-Id`. Trace, correlation
and transport headers still follow their normal rules.

Deploy this gateway with Users 2.1.0 or later, which creates
`session:{userId}:{sid}` keys. The gateway does not read the legacy layout.
Rolling back only the gateway later breaks sessions created by the new Users
build. Before assessment emission is enabled, give the gateway read access to
the Redis where Users writes `assessment:<aid>`.

New release settings and defaults are listed above: assessment revocation
`read-timeout=2s` and `retry-after=5s`; `assets-timeout=30s`; Git/SSE concurrency, header, idle,
connect, total duration and retry settings; and invitation strict `10/10` and
relaxed `30/30` capacity/refill tiers. Staff endpoints reuse those tiers and
introduce no extra environment variables.

---

## 11. Production profile

`SPRING_PROFILES_ACTIVE=prod` loads `src/main/resources/application-prod.yml`
on top of `application.yml`. It exists so that the gateway **never starts in
production with a missing or empty deployment setting**, never serves the API
docs and never falls back to the default allowlist in silence. Loopback values
such as `localhost` are **not** rejected: a single-host deployment can
legitimately use them; what the profile removes is the *default* that supplied
them. Development (no profile) does not change.

### Required variables

| Variable | Property | Why it has no default |
|---|---|---|
| `REDIS_HOST` | `spring.data.redis.host` | Without its Redis the gateway rejects every authenticated request (fail-closed); a default would hide a missing variable until the first login. |
| `JWKS_URI` | `spring.security.oauth2.resourceserver.jwt.jwk-set-uri` | Already had no default; `JWKS_URI=` (set but empty) resolved to `""` and still started. |
| `EUREKA_URL` | `eureka.client.service-url.defaultZone` | The development default (`localhost:8761`) would hide a missing variable. |
| `GATEWAY_ALLOWLIST` | `gateway.routing.allowlist` | The base default is `users-service` only: every other service would answer 404 `route-not-found` without any warning. |

Optional, with the same defaults as development: `REDIS_PORT` (`6379`) and
`REDIS_PASSWORD` (empty). An empty `REDIS_PASSWORD` means **no password**: Spring
Data turns it into `RedisPassword.none()` and Lettuce sends no `AUTH`
(`ProdProfileOpenApiIT` proves it against a Redis without a password).

### What it switches off, and what it keeps

| Setting | Prod value | Notes |
|---|---|---|
| `springdoc.api-docs.enabled`, `springdoc.swagger-ui.enabled` | `false`, fixed | `OPENAPI_ENABLED` is ignored. `/api/docs/v3/api-docs`, `/api/docs/ui` and `/api/docs/swagger-ui/**` answer 404. |
| `spring.web.resources.add-mappings` | `false` | Spring Boot maps `/webjars/**` by itself, whatever springdoc says: without this a signed-in user still got the Swagger UI webjar with a 200. The gateway serves no static content of its own. |
| `gateway.session.legacy-fallback.enabled` | `true` (`GATEWAY_SESSION_LEGACY_FALLBACK_ENABLED`) | Same as development, on purpose: users-service 2.0.0, which the server runs, writes only the legacy `session:{userId}` key, so turning it off there answers 401 `session-closed` to every session. Set the variable to `false` only after users-service >= 2.1.0 has been deployed in that environment for longer than one access-token TTL. |
| `gateway.variants.enabled` | `false` (`GATEWAY_VARIANTS_ENABLED`) | Same default as development. The deployed environment enables variants with `GATEWAY_VARIANTS_HINTS=*` on purpose, and the profile allows it. |

Routes need no prod setting: every destination is `lb://<service-id>`, resolved
through discovery (`ProdProfileOpenApiIT` pins it, variant lanes included).

### What fails at startup

`ProdConfigurationGuard` fails during context refresh, before the application
beans are created, with one message listing **every** problem and never a
resolved value. A variable that is set but blank:

```
The prod profile requires a non-blank value for: spring.data.redis.host, gateway.routing.allowlist. Set the matching environment variables (see application-prod.yml); there are no development defaults.
```

A placeholder that cannot be resolved, nested ones included, is reported on its
own and names only the missing variable. Spring's own message is not reused
because it quotes the whole value, and a Eureka URL may carry credentials:

```
Could not resolve eureka.client.service-url.defaultZone: placeholder 'DISCOVERY_HOST' has no value.
```

It also refuses an override that switches back on `springdoc.api-docs.enabled`,
`springdoc.swagger-ui.enabled` or `spring.web.resources.add-mappings` (for
example `SPRINGDOC_API_DOCS_ENABLED=true`). The two springdoc switches are read
the way springdoc reads them: its `@ConditionalOnProperty` has no `havingValue`,
so every value except a literal `false` (any case) leaves the docs on, and
`off`, `0`, `no` or an empty value count as on. `spring.web.resources.add-mappings`
is bound as a boolean, so `TRUE`, `1`, `yes` and `on` count as on there. It sets
no rule on variant routing and does not reject loopback hosts.

`ProdConfigurationGuardTest` also fails when `application-prod.yml` gains a
`${VAR}` without a default that `REQUIRED_KEYS` does not list.

Running the prod profile on a laptop without these variables therefore does
not start. That is the point: the message says which variable is missing.

### Activating it

Set `SPRING_PROFILES_ACTIVE=prod` in the gateway's container environment, next
to the required variables above. Two dependencies are outside this repository:

- **Compose activation** belongs to Taiga 9829 (production compose, not yet
  assigned): `tpi-system-compose` passes `JWKS_URI`, `REDIS_HOST`, `REDIS_PORT`
  and `EUREKA_URL` to the gateway, but not `SPRING_PROFILES_ACTIVE`, and
  `GATEWAY_ALLOWLIST` comes from `registry/generated/platform.env`.
- **The server runs the pinned image `2.0.0`** (`.env.server.example`). Nothing
  in this profile reaches it until a new image is published (Taiga 9830).

Before switching the profile on in a running environment, start that compose
once with `SPRING_PROFILES_ACTIVE=prod` and check that the gateway comes up.

## Teacher local Git

Teacher desktop Git and one-use bootstrap exchange have exact method/path/query
routes that delegate credential verification to Practical Challenge. Browser
credential management remains session-authenticated. See
[Teacher local Git](TEACHER-LOCAL-GIT.md) for the route matrix, streaming limits,
shared Redis attempt budget and deployment acceptance checks.


## Agent principal (MCP for professors)

`type=agent` tokens are exchanged by users-service from a personal access
token and travel only in `Authorization: Bearer` (a cookie is rejected).
Claims: `aud=api-gateway` (single string), mandatory `org_id`, `pat_id`,
`client_id`, `scope` (subset of `agent.read agent.draft agent.rubric.write agent.roster.read`),
`roles=["PROFESSOR"]`, `est`/`pwd`/`onb`, `exp - iat <= 900 s`.

| Step | Order | Behaviour |
|---|---|---|
| `AgentRevocationGuard` (WebFilter) | 5 | Reads `agent:<pat_id>` uncached; absent is 401 `agent-revoked` (or `agent-token-expired` when the JWT is already past `exp`), Redis failure or timeout is 503 with `Retry-After`. Skips public routes. |
| `PrivateRouteGuard` | 40 | Shape validation (`AgentTokenShapeValidator`). |
| `AccountStateGuard` | 50 | `est`/`pwd`/`onb`, with no exempt prefixes for agents. |
| `ServiceAudienceFilter` | 60 | `aud` must be exactly `api-gateway`. |
| `AgentAllowlistFilter` | 63 | Default-deny by (method, path template, scope) from `agent-routes.yml`; 403 `access-denied` with `reason` `agent-route-not-allowed` or `agent-scope-missing`. Everything under `/api/users/**` is denied. |
| `OrganizationServiceGuard` | 65 | An agent without organization is rejected on every route class. |
| `IdentityPropagationFilter` | 70 | Services see `X-Principal-Type: user`, role `PROFESSOR`, plus `X-Agent-Client-Id` and `X-Agent-Scopes` taken only from the signed token. Both headers are reserved and stripped on every route. |

`agent-routes.yml` is the closed allowlist; the versioned manifest
`src/test/resources/agent-route-inventory.json` must stay equal to it
(`AgentRouteInventoryTest`). Rate limits: `/api/users/public/auth/agent-tokens/exchange`
(IP, 120/min) is declared before the broad `/public/auth/**` entry, and
`/api/mcp/public/**` has its own per-IP entry; the per-PAT limit lives in users-service.

Student roster: one row, `GET /api/course/course-cohorts/{courseCohortId}/roster`, is the
only route that names people and the only one under `agent.roster.read`. That scope is
never implied by `agent.read`: the professor must tick it when creating the token, and
`agent.roster.read` alone opens no other route (`AgentRouteInventoryTest`). The body is
each student's display name and enrollment status, and nothing else. The course guard
is the second wall: it requires the scope again from `X-Agent-Scopes` (set here only from
the signed token), serves only a cohort the professor teaches (403
`agent.cohort_not_taught`) and refuses any query parameter (400). The participants list,
students and student-roster routes stay denied. Deploy order: the course release that
ships the route and its guard first, then this gateway, then the MCP tool. Until
users-service can issue the scope, no token carries it and the row is unreachable.

Market (phase 4) adds nine rows: five `agent.read` reads of the cohort's market
(`GET /api/market/templates`, `GET /api/market/courses/{courseId}/catalog/manage`,
`/chests`, `/goals`, `/auctions/drafts`) and four `agent.draft` creations capped at
64 KiB (`POST` on the same `catalog/manage`, `chests`, `goals` and `auctions/drafts`).
Every other market route stays denied, in particular `PATCH .../catalog/manage/{offerId}`
(activation), every `publish`, `schedule`, `open`, `cancel`, `close` and `DELETE`,
the casino and its bank, orders, bids and goal contributors. The market's own
`AgentRequestGuardFilter` is the second wall: drafts only, no AI credits or coin
boosts, capped prices, and only cohorts the professor teaches.

Deploy order: the gateway never inspects the bodies of these `POST` routes, so the
draft-only guarantee (`active=false`, `publish=false`, `on_failure=REFUND`) is enforced
only by the market guard (tpi-market PR 433). Deploy that guard before enabling these
routes; the same guard also enforces cohort ownership on the four cohort-scoped `GET`
routes (`GET /api/market/templates` is not tied to a cohort).
