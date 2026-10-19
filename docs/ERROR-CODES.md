# Gateway error codes

Every rejection the gateway writes carries a stable **`code`**. Clients switch
on `code` and pick their own (translated) text from it; `title` and `detail`
are for humans reading logs and must never be parsed. **`code` is the source
of truth**; `type` is kept unchanged because other services (tpi-market,
tpi-accounting, the desktop client) already key on it.

The constant name is the wire value (`GatewayErrorCode` in
`constants/GatewayErrorCode.java`): a code is never renamed or reused.

## Body

Before (every key still present, unchanged):

```json
{
  "type": "https://tpi.utn.frc/errors/too-many-attempts",
  "title": "Too many attempts",
  "status": 429,
  "detail": "Request limit exceeded. Try again later.",
  "instance": "/api/users/public/auth/login",
  "request_id": "6f1c..."
}
```

After:

```json
{
  "type": "https://tpi.utn.frc/errors/too-many-attempts",
  "title": "Too many attempts",
  "status": 429,
  "detail": "Request limit exceeded. Try again later.",
  "instance": "/api/users/public/auth/login",
  "request_id": "6f1c...",
  "code": "GATEWAY_RATE_LIMITED",
  "params": { "retryAfterSeconds": 42 },
  "errors": [],
  "timestamp": "2026-10-19T12:34:56Z"
}
```

| Key | Always | Notes |
|---|---|---|
| `code` | yes | One of the codes below. |
| `params` | yes | Named values for the client's message; `{}` when there are none. Never carries internal data (claim names, upstream hosts, stack traces — DEC-44). |
| `errors` | yes | Always `[]`: the gateway does no field validation. |
| `timestamp` | yes | ISO-8601 UTC, truncated to seconds. |
| `request_id` | no | Only when the request carried `X-Request-Id`, as before. |
| `account_status` | no | Root-level legacy copy on `USERS_PENDING_ACCOUNT` only; prefer `params.accountStatus`. |

Top-level keys are snake_case; keys inside `params` are camelCase — the same as
tpi-users, whose `ApiException#with` mirrors each snake_case root extra into
`params` in camelCase.

## Codes

| `code` | `type` (`https://tpi.utn.frc/errors/…`) | HTTP | `params` | Raised by | Shared with users-service |
|---|---|---|---|---|---|
| `UNAUTHENTICATED` | `not-authenticated` | 401 | — | Security chain, `PrivateRouteGuard`, `AccountStateGuard`, `ServiceAudienceFilter` (malformed assessment audience), `AssessmentRevocationGuard` | yes |
| `FORBIDDEN` | `access-denied` | 403 | — | Security chain, error handler, assessment transport admission | yes |
| `ROUTE_NOT_FOUND` | `route-not-found` | 404 | — | Error handler, direct `/fallback/**` call, disabled SSE lane | yes |
| `METHOD_NOT_ALLOWED` | `method-not-allowed` | 405 | — | Error handler | yes (type differs, see below) |
| `SERVICE_UNAVAILABLE` | `service-unavailable` | 503 | `retryAfterSeconds` (optional) | `SessionGuard`, `AssessmentRevocationGuard`, `BulkheadFilter`, breaker fallback, error handler for an unmapped 503 | yes (type differs, see below) |
| `INTERNAL_ERROR` | `unexpected-error` | 500 (any other 5xx) | — | `GatewayErrorHandler`, error handler for unmapped 5xx | yes (type differs, see below) |
| `USERS_SESSION_CLOSED` | `session-closed` | 401 | — | `SessionGuard` | yes |
| `USERS_PENDING_ACCOUNT` | `pending-account` | 403 | `accountStatus` | `AccountStateGuard` | yes |
| `USERS_PASSWORD_CHANGE_REQUIRED` | `password-change-required` | 403 | — | `AccountStateGuard` | yes |
| `USERS_ONBOARDING_PENDING` | `onboarding-pending` | 403 | — | `AccountStateGuard` | yes |
| `GATEWAY_RATE_LIMITED` | `too-many-attempts` | 429 | `retryAfterSeconds` | `RateLimitFilter` | no |
| `GATEWAY_SERVICE_OVERLOADED` | `service-overloaded` | 503 | `retryAfterSeconds` | Assessment transport admission (Git/SSE lane full) | no |
| `GATEWAY_UPSTREAM_UNAVAILABLE` | `gateway-upstream-unavailable` | 503 | `retryAfterSeconds` | Assessment transport lifecycle | no |
| `GATEWAY_ASSESSMENT_REVOKED` | `assessment-revoked` | 401 | — | `AssessmentRevocationGuard` | no |
| `GATEWAY_INVALID_AUDIENCE` | `invalid-audience` | 403 | — | `ServiceAudienceFilter` (`aud` does not name the destination) | no |
| `GATEWAY_REQUEST_REJECTED` | `unexpected-error` | the actual 4xx (400, 409, 415, …) | — | Error handler for any unmapped 4xx | no |

`retryAfterSeconds` is always the same number as the `Retry-After` header, which
is the wait rounded up to whole seconds with a minimum of 1 (400 ms is `1`,
1500 ms is `2`). It is present only when the header is: an unmapped 503 has no
known wait, so it sends `params: {}` and no `Retry-After`.
`accountStatus` is the `est` claim of the token; like users-service, only the
pending-account answer carries it.

### Statuses without a dedicated rejection

A `ResponseStatusException` that reaches the error handler keeps its own
status (even a non-standard one such as 499 or 520) and takes the shared code
of that status:

| Status | `code` | `type` |
|---|---|---|
| 401 | `UNAUTHENTICATED` | `not-authenticated` |
| 403 | `FORBIDDEN` | `access-denied` |
| 404 | `ROUTE_NOT_FOUND` | `route-not-found` |
| 405 | `METHOD_NOT_ALLOWED` | `method-not-allowed` |
| 503 | `SERVICE_UNAVAILABLE` | `service-unavailable` |
| any other 5xx | `INTERNAL_ERROR` | `unexpected-error` |
| any other status | `GATEWAY_REQUEST_REJECTED` | `unexpected-error` |

The title is the standard reason phrase, or "Unexpected error" for a status
without one. The `type` is the one of the code, so an unmapped 401 or 503 now
carries `not-authenticated` or `service-unavailable` instead of
`unexpected-error`.

Two codes share the `unexpected-error` type: the status tells them apart
(5xx is `INTERNAL_ERROR`, a 4xx without its own code is `GATEWAY_REQUEST_REJECTED`) — one
more reason to switch on `code`, not `type`.

## Known divergences from users-service

The shared codes keep the same name and HTTP status on both services, so the
client needs one branch per code whoever answered. Their `type` differs in
three cases; the gateway keeps its own because other services key on it:

| `code` | users-service `type` | gateway `type` |
|---|---|---|
| `METHOD_NOT_ALLOWED` | `route-not-found` | `method-not-allowed` |
| `INTERNAL_ERROR` | `internal-error` | `unexpected-error` |
| `SERVICE_UNAVAILABLE` | several (`service-unavailable`, `storage-unavailable`, `course-unavailable`, `google-unavailable`) | `service-unavailable` |

`SharedErrorCodesContractTest` pins the shared names, statuses and the types
that do match, and documents these divergences.

## Deprecated static writer

`ProblemDetails.write(...)` and `ProblemDetails.withRetryAfter(...)` keep their
signatures for callers that have not moved to `ProblemWriter` yet. They deduce
the code from `type` (unknown types, and `unexpected-error`, fall back to the
table above by status), mirror an `account_status` extra as
`params.accountStatus`, and stamp the timestamp from the UTC system clock. New
code injects `ProblemWriter` and passes the code explicitly.

## Extras

A filter can leave extra root keys under `ProblemWriter.ATTR_EXTRAS` (the
account gate puts `account_status` there). They are merged without overriding:
the contract keys (`type`, `title`, `status`, `detail`, `instance`,
`request_id`, `code`, `params`, `errors`, `timestamp`) always win, and the
attribute is removed once the body is written. The old
`ProblemDetails.ATTR_EXTRAS` is a deprecated alias of the same attribute.

`ProblemWriter` reads its timestamps from the UTC system clock (there is no
global `Clock` bean); tests build it with a fixed `Clock`.
