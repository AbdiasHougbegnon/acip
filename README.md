# ACIP — Agentic Career Intelligence Platform

Plateforme multi-agents qui trouve des offres d'alternance, prépare pour chacune un CV et une lettre vérifiés, puis
soumet la candidature après validation humaine. Toute l'IA tourne **en local avec Ollama** : aucune donnée
personnelle n'est envoyée à un fournisseur de modèle.

> **État : étape I1 (profil).** File des tâches IA, worker Python, gestionnaire de modèles et banc d'essai (I0) ;
> profil du candidat, téléversement versionné du document et de la photo, extraction locale du parcours, écran de
> relecture en Angular (I1). Les étapes suivantes (génération des dossiers, tests ATS, collecte, soumission) sont
> décrites dans le dossier de conception.

## Architecture

```
Angular 22 ──REST──▶ Backend Spring Boot ──JDBC──▶ PostgreSQL 17 + pgvector
                               ▲
                               │ tire les tâches (bail + jeton)
                               │
                         Worker IA Python ──API locale──▶ Ollama (qwen3.5, llama3.2, embeddings)
```

- **Seul le backend touche la base, seul le worker parle à Ollama** ([ADR 0001](docs/adr/0001-monolithe-modulaire-et-worker-ia.md)).
- **File des tâches dans PostgreSQL** avec `FOR UPDATE SKIP LOCKED`, bail renouvelable et jeton : aucune tâche
  perdue, aucun résultat enregistré deux fois, reprise automatique après une panne
  ([ADR 0002](docs/adr/0002-file-de-taches-dans-postgresql.md)).
- **Sorties LLM structurées** : schéma JSON imposé à Ollama, validation Pydantic, réessais bornés.
- **Garde-fou mémoire** : le worker refuse de charger un modèle que la machine ne peut pas tenir, et rend la tâche
  sans consommer de tentative.
- **Contrats partagés** : [`contracts/ai-task.v1.schema.json`](contracts/ai-task.v1.schema.json) ; les mêmes exemples
  sont vérifiés par les tests Java et Python. Le profil suit [`contracts/profile.v1.schema.json`](contracts/profile.v1.schema.json).
- **Profil traçable** : chaque élément garde son origine (document téléversé, saisie, ajout d'un agent). Les faits
  verrouillés (identité, formations, diplômes, certifications, entreprises, dates) ne sont jamais réécrits par un
  agent ; une entreprise ou une école que le modèle croit lire mais qui n'est pas dans le document devient une
  question au lieu d'un fait ([ADR 0006](docs/adr/0006-profil-et-interface-angular.md)).

## Démarrer en local (Windows)

Prérequis : Java 25, Node 22.22 ou plus, Docker Desktop, [uv](https://docs.astral.sh/uv/), [Ollama](https://ollama.com).

```powershell
.\scripts\setup.ps1                     # crée .env avec des secrets aléatoires
docker compose up -d                    # PostgreSQL + pgvector sur 127.0.0.1:5433
ollama pull qwen3.5; ollama pull llama3.2

cd backend;   .\mvnw.cmd spring-boot:run    # API sur http://127.0.0.1:8080
cd ai-engine; uv sync; uv run acip-worker   # worker IA
cd frontend;  npm ci; npm start             # interface sur http://127.0.0.1:4200
```

Pour essayer sans données personnelles : téléverser [`docs/demo/profil-fictif.txt`](docs/demo/profil-fictif.txt) et
[`docs/demo/photo-fictive.png`](docs/demo/photo-fictive.png) (personne, écoles et entreprises inventées).

Mettre une tâche de test en file et suivre son état :

```powershell
Invoke-RestMethod -Method Post http://127.0.0.1:8080/api/v1/ai-tasks -ContentType application/json `
  -Headers @{ 'X-Requested-By' = 'acip' } -Body '{"type":"llm.ping","payload":{"role":"extraction"}}'
Invoke-RestMethod http://127.0.0.1:8080/api/v1/settings/models   # routage, modèles installés, modèles manquants
```

Banc d'essai des modèles sur la machine : `uv run acip-bench` (ou `POST /api/v1/settings/models/benchmark`).

## Tests

```powershell
cd backend;   .\mvnw.cmd verify      # file, bail, reprise, sécurité, contrats (PostgreSQL via Testcontainers)
cd ai-engine; uv run pytest          # worker, extraction du profil, JSON invalide, mémoire (services simulés)
cd frontend;  npx ng test            # fusion du brouillon dans le profil, application
```

La CI GitHub Actions lance les trois suites et vérifie qu'aucun secret n'est publié (gitleaks).

## Données et confidentialité

- Profil, CV, photo, mails, base et `.env` restent hors du dépôt (`data/` et `.env` sont ignorés par Git).
- Le backend et l'API interne n'écoutent que sur `127.0.0.1` ; l'API du worker exige un jeton ; toute écriture sur
  l'API publique exige l'en-tête `X-Requested-By` (un site tiers ne peut pas agir à ta place).
- Le document et la photo sont téléversés dans l'appli, jamais écrits dans le code. Supprimer une version efface le
  fichier, le texte extrait et les données de la tâche IA.
- L'outil respecte les conditions des plateformes : pas de collecte automatisée sur LinkedIn ni Indeed, aucun
  contournement de CAPTCHA.

## Décisions d'architecture

Voir [`docs/adr/`](docs/adr/).
