# TPI

Este proyecto es parte del Trabajo Práctico Integrador (TPI) realizado durante el año 2026, 
de la asignatura Programación IV y Metodología de Sistemas II de la carrera 
"Tecnicatura Universitaria en Programación" de la 
"Universidad Tecnológica Nacional - Facultad Regional Córdoba".

## Organization service access

An active organization without an explicit `gateway.organizations.enabled-services`
entry has no service access by default. The matrix is keyed by organization UUID
only; the gateway knows no organization in particular, so every organization,
TUP included, needs an explicit entry. An
empty list keeps an organization closed. Redis organization status remains
required for access. See the [Gateway reference](docs/GATEWAY-REFERENCE.md#organization-service-matrix)
for configuration details.

## Production profile

Run the gateway in production with `SPRING_PROFILES_ACTIVE=prod`. The profile
has no defaults for deployment settings: it needs `REDIS_HOST`, `JWKS_URI`,
`EUREKA_URL` and `GATEWAY_ALLOWLIST`, refuses to start when any of them is
missing or empty (loopback values such as `localhost` are accepted), and answers
404 on the API docs. It keeps the legacy session fallback on until users-service
>= 2.1.0 has been deployed for longer than one access-token TTL. Details in
[docs/GATEWAY-REFERENCE.md, section 11](docs/GATEWAY-REFERENCE.md#11-production-profile).
