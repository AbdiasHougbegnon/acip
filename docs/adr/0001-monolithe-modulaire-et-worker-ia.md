# ADR 0001 — Monolithe modulaire Spring Boot et worker IA séparé qui tire les tâches

- Statut : accepté
- Date : 2026-12-16

## Contexte

Le cahier des charges sépare la logique métier (Java) de l'intelligence artificielle (Python) et interdit au moteur
IA d'accéder directement aux tables métier. La plateforme tourne sur un seul portable sans GPU : une génération peut
durer plusieurs minutes, et une seule inférence peut tourner à la fois.

## Décision

- Un **monolithe modulaire** Spring Boot porte tout le métier (un package par module, couches api / application /
  domain / infrastructure). Pas de microservices.
- Un **worker Python sans état** tire les tâches au backend (`POST /internal/ai-tasks/lease`), les exécute avec Ollama
  et rend le résultat. Le backend n'appelle jamais le worker.
- Le worker ne parle qu'au backend et à Ollama, tous deux sur `127.0.0.1`. Il n'a ni accès à la base, ni à Internet,
  ni aux secrets métier.

## Conséquences

- Une génération de 30 minutes ne tient aucune requête HTTP ouverte.
- Le nombre de workers fixe la concurrence : un worker = une inférence à la fois (backpressure naturel).
- Une offre ou un mail piégé ne peut, au pire, que produire un mauvais résultat, contrôlé ensuite par du code.
