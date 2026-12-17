# ADR 0003 — Versions figées à l'étape I0

- Statut : accepté
- Date : 2026-12-16

## Décision

| Composant | Version | Vérification |
| --- | --- | --- |
| Java | 25 LTS (25.0.3) | installé sur la machine cible |
| Spring Boot | 4.2.0 | version stable par défaut de start.spring.io au 2026-12-16, compatible Java 25 |
| PostgreSQL | 17, image `pgvector/pgvector:pg17` | même image en local, en test (Testcontainers) et en CI |
| Python | 3.13 | installé, géré par uv |
| Ollama | 0.40.22 | installé sur la machine cible |
| Maven | wrapper du projet (`mvnw`) | — |

## Écart avec le dossier de conception

Spring Modulith, prévu pour vérifier les frontières entre modules, n'existe qu'en version milestone (2.2.0-M1) pour
Spring Boot 4.2. Il est reporté à sa première version stable compatible. D'ici là, les frontières sont tenues par la
structure en packages et la revue de code.
