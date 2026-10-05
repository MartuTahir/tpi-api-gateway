# Variant routing

Lets several versions of the same micro run at once and lets the caller pick one with the
`X-Tpi-Variant` header. Off by default.

## Settings

| Variable | Default | Meaning |
|---|---|---|
| `GATEWAY_VARIANTS_ENABLED` | `false` | Master switch. Off = stock round-robin, header ignored. |
| `GATEWAY_VARIANTS_HINTS` | empty | Allowlist of hints (CSV). Empty = no hint can select a variant. A lone `*` = any well-formed hint that a registered instance of the service declares: nobody has to be added to a list, the name an instance registers (`metadata.hint`) is what the caller sends. `*` cannot be mixed with named hints. |
| `GATEWAY_VARIANTS_EXCLUDED_SERVICES` | `users-service` | Services that never get a variant lane. |
| `GATEWAY_VARIANTS_LANE_TIMEOUT` | `28s` | Time limit of the variant lane breaker (above the production `GATEWAY_TIMEOUT` of 25 s, below nginx's 30 s read timeout). |

## Rules

1. The header is `X-Tpi-Variant: h1[,h2...]`: 1 to 5 hints, bare commas, each hint `[a-z0-9]` with inner
   hyphens, 1 to 24 characters, lower case. Anything else is dropped.
2. The first hint that is allowed and matches an instance wins; otherwise stable instances serve.
3. Without a valid header only stable instances serve; an instance with `metadata.hint` is never stable.
4. A service with only hinted instances and no match answers 503.
5. `X-Tpi-Served-By: <instance-id>` answers hinted requests only.
6. A request enters a second route (the variant lane) only when it carries exactly one `X-Tpi-Variant` line,
   valid per rule 1, with at least one usable hint: one on `GATEWAY_VARIANTS_HINTS` or, when that is `*`, one
   that an instance of that service declares. The lane has its own breaker
   `<service>.variant` and its own bulkhead key. Everything else (no header, a malformed or repeated header, a
   hint that is not on the list, an empty list) runs on the stable route with today's breaker, bulkhead, time
   limit and cookies (with `*`, a hint that no instance of the service declares is plain stable traffic too). The
   stable route, breaker and bulkhead are unchanged.
7. On the lane the `fu_at` cookie is removed before the micro sees the request.

## Before turning it on in an environment

Check that no registered instance already carries a `hint` metadata key:
`curl -s -H 'Accept: application/json' $EUREKA/eureka/apps`. With the flag off such an instance would still
receive stock round-robin traffic; with the flag on it stops being stable.

## Tests

The flag-off control test (`VariantRoutingDisabledIT`) must run with `GATEWAY_VARIANTS_ENABLED` **unset**:
the environment variable beats `@DynamicPropertySource` inside LoadBalancer child contexts.
