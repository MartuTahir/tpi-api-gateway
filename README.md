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

## Production profile

Run the gateway in production with `SPRING_PROFILES_ACTIVE=prod`. The profile
has no defaults for deployment settings: it needs `REDIS_HOST`, `JWKS_URI`,
`EUREKA_URL` and `GATEWAY_ALLOWLIST`, refuses to start when any of them is
missing or empty (loopback values such as `localhost` are accepted), and answers
404 on the API docs. It keeps the legacy session fallback on until users-service
>= 2.1.0 has been deployed for longer than one access-token TTL. Details in
[docs/GATEWAY-REFERENCE.md, section 11](docs/GATEWAY-REFERENCE.md#11-production-profile).
