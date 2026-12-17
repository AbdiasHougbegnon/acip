# ADR 0004 — Inventaire et mesures des modèles poussés par le worker

- Statut : accepté
- Date : 2026-12-16

## Contexte

Le dossier de conception (§6) prévoyait une petite API FastAPI dans le worker (`/health`, `/models`) pour que
l'interface consulte les modèles installés. Or seul le worker doit parler à Ollama (ADR 0001).

## Décision

Pas de serveur HTTP dans le worker. C'est lui qui pousse au backend :

- l'inventaire d'Ollama (nom, empreinte, taille, quantification, capacités, contexte, chargé ou non), au démarrage puis
  toutes les 10 minutes : `PUT /internal/models/inventory` ;
- les mesures du banc d'essai : `POST /internal/model-benchmarks`.

Le backend garde le routage rôle → modèle (`model_route`), relu par le worker avant chaque tâche, et signale les rôles
dont le modèle n'est pas installé (`GET /api/v1/settings/models`).

## Conséquences

Un processus et un port de moins. L'interface lit tout au même endroit, et le worker reste un simple client.
