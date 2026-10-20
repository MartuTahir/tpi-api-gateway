# TPI

Este proyecto es parte del Trabajo Práctico Integrador (TPI) realizado durante el año 2026, 
de la asignatura Programación IV y Metodología de Sistemas II de la carrera 
"Tecnicatura Universitaria en Programación" de la 
"Universidad Tecnológica Nacional - Facultad Regional Córdoba".

## Production profile

Run the gateway in production with `SPRING_PROFILES_ACTIVE=prod`. The profile
has no development defaults: it needs `REDIS_HOST`, `JWKS_URI`, `EUREKA_URL` and
`GATEWAY_ALLOWLIST`, refuses to start when any of them is missing or blank, and
answers 404 on the API docs. Details in
[docs/GATEWAY-REFERENCE.md, section 11](docs/GATEWAY-REFERENCE.md#11-production-profile).
