# TPI

Este proyecto es parte del Trabajo Práctico Integrador (TPI) realizado durante el año 2026, 
de la asignatura Programación IV y Metodología de Sistemas II de la carrera 
"Tecnicatura Universitaria en Programación" de la 
"Universidad Tecnológica Nacional - Facultad Regional Córdoba".

## Organization service access

An active organization without an explicit `gateway.organizations.enabled-services`
entry uses the configured `gateway.organizations.default-enabled-services` list.
The default is an explicit list of registered service segments; it does not
enable future services automatically. An entry in the UUID-keyed matrix overrides
that list, and an empty entry keeps the organization closed. Redis organization
status remains required: suspended, missing, and unknown statuses do not grant
access. See the [Gateway reference](docs/GATEWAY-REFERENCE.md#organization-service-matrix)
for configuration details.

## Signed organization context

For a service token, the gateway removes every incoming `X-Organization-Id` and
sets it only from the signed UUID `org_id` claim. Person tokens keep their
existing claim-derived header. On private routes, `organization_id` is only a
consistency check: a malformed value returns 400, a different value returns
403 `organization-mismatch`, and it never supplies missing organization
context. A service token without a valid `org_id` on a `SERVICE_TENANT` route
returns 403 `organization-required`.

Route classes use method/path patterns in `gateway.routing.organization-route-classes`
alongside the existing allowlist: `PLATFORM`, `SERVICE_ORGLESS`, and
`SERVICE_TENANT` are configured there; `PUBLIC` continues to use
`PublicRouteMatcher`. `SERVICE_TENANT` covers the routed API path by default,
while more specific patterns take precedence. Global parameter reads are
`GET`-only `SERVICE_ORGLESS`; writes and the effective course-defaults read
remain tenant-scoped. The [Gateway reference](docs/GATEWAY-REFERENCE.md#organization-context-classes)
lists the current paths and error contract.

## Production profile

Run the gateway in production with `SPRING_PROFILES_ACTIVE=prod`. The profile
has no defaults for deployment settings: it needs `REDIS_HOST`, `JWKS_URI`,
`EUREKA_URL` and `GATEWAY_ALLOWLIST`, refuses to start when any of them is
missing or empty (loopback values such as `localhost` are accepted), and answers
404 on the API docs. It keeps the legacy session fallback on until users-service
>= 2.1.0 has been deployed for longer than one access-token TTL. Details in
[docs/GATEWAY-REFERENCE.md, section 11](docs/GATEWAY-REFERENCE.md#11-production-profile).
