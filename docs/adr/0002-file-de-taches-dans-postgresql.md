# ADR 0002 — File des tâches IA dans PostgreSQL, avec bail et jeton

- Statut : accepté
- Date : 2026-12-16

## Contexte

Aucune tâche ne doit être perdue ni traitée deux fois, y compris si le worker, Ollama ou la machine s'arrêtent en
pleine génération. Le volume reste faible : quelques centaines de tâches par jour.

## Décision

- Table `ai_task` dans PostgreSQL. Prise de tâche par `UPDATE … WHERE id = (SELECT … FOR UPDATE SKIP LOCKED LIMIT 1)`.
- Chaque prise crée un **jeton de bail** unique et une échéance (10 min, prolongée par battement de cœur).
  Toute écriture du worker (résultat, échec, rendu) doit présenter le jeton du bail en cours.
- Une tâche dont le bail expire est remise en file par un balayage périodique, aussi lancé peu après le démarrage.
- Échec réessayable : délai de 1 min, 5 min, 30 min puis 2 h ; au-delà du maximum de tentatives, état `DEAD`
  (file des échecs). « Rendre » une tâche (mémoire insuffisante, Ollama arrêté) ne consomme pas de tentative.
- Clé d'idempotence unique : remettre deux fois la même demande en file renvoie la même tâche.
- Chaque tentative terminée est tracée dans `agent_run` (modèle, version du prompt, durée, tokens, erreur).

## Alternatives écartées

RabbitMQ ou Redis : un service de plus à installer et superviser, sans gain mesurable à ce volume, et sans
transaction commune avec les données métier.

## Conséquences

Un résultat arrivé après l'expiration de son bail est refusé (409) : la tâche a déjà été rendue à la file, et seul
le bail en cours peut l'achever. Ce comportement est couvert par `AiTaskQueueTests`.
