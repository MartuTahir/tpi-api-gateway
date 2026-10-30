# Person-session admission v1

`SessionValidator` uses `authoritySessionRepository`, a reactive Users client,
for every USER-token request. SERVICE and assessment behavior is unchanged.
The old Redis/Caffeine repository remains available for compatibility but is
not the person-admission authority. There is no positive/negative decision cache
and no fallback to cached Redis acceptance.

Internal request: `GET /internal/session-admission/v1/{userId}/{sid}`.
Response: `{"version":1,"active":true|false}`. Only HTTP 200, integer version 1
and a JSON boolean are accepted; coercible strings/numbers are invalid.
False closes the session; timeout, every other status, empty/malformed
or unsupported responses are unverifiable (existing 503 + Retry-After contract).
No browser JWT, refresh token or cookies are forwarded to this endpoint.

Configuration (no Compose changes required):

| Property | Default | Meaning |
|---|---|---|
| `gateway.session-admission.base-url` | `http://users-service` | Existing load-balanced discovery ID |
| `gateway.session-admission.timeout` | `PT2S` | Strictly positive whole-response timeout |

Users checks exact SID, family tombstone and current committed SQL epoch.
Consequently, the next admission beginning after revocation commits/completes
is denied without the former three-second cache window. Requests admitted before
revocation and established streams are outside this admission-only guarantee.
During authority-store failure, deny with 503, never accept a previous success.

The path is outside public `/api/{service}/**` routes; Users must remain private
and must be upgraded first. See Users `docs/session-revocation-integrity.md`
for V211, coordinated cutover, poller compatibility and safe rollback. An old
Gateway node still permits old cached authority; remove all such nodes before
declaring the security cutover complete. SQL capacity/latency is now part of
person-admission availability.

`AuthoritySessionRepositoryTest` covers the HTTP contract. `SessionCacheIT`
covers next-request closure, actual ephemeral Redis outage through the contract
fixture, and absence of a public internal-protocol route. The fixture models
Users' response; real SQL fencing is independently exercised in Users integration
tests, not simulated by this Gateway fixture. `PipelineOrderIT` checks unchanged
identity/session-filter ordering with synthetic signed JWTs.
