# ACIP — Agentic Career Intelligence Platform

Plateforme multi-agents qui trouve des offres de stage, d'alternance et d'emploi, prépare pour chacune un CV et une lettre de motivation
ciblés, les fait passer par 10 tests ATS avec une boucle d'optimisation, puis soumet la candidature dans Chrome après
ta validation. Toute l'IA tourne **en local avec Ollama** : aucune donnée personnelle n'est envoyée à un fournisseur
de modèle.

> **État : étapes I0 à I8 développées et testées** (critères d'acceptation A à R en tests de bout en bout ; pour R, la vérification sur une vraie offre reste à faire). Restent à
> faire par l'utilisateur : créer la clé La bonne alternance, configurer IMAP/SMTP, et renseigner l'ATS des
> entreprises suivies. Voir « Ce qui reste » plus bas.

## Ce que fait l'appli

1. **Collecte** toutes les 2 heures : API La bonne alternance (Île-de-France, métiers de l'informatique), sites
   carrières des entreprises suivies (CAC 40 et ajouts) qui publient par Greenhouse, Lever ou SmartRecruiters,
   alertes e-mail lues en IMAP (lecture seule). Dédoublonnage, historique des passages. Sur les sites carrières, le
   filtre garde les contrats (alternance, stage, CDI, CDD) du domaine informatique, réglable dans Réglages → Sources d'offres ;
   le lieu se filtre avec « Lieux recherchés » de ton profil (vide : partout, accents et casse ignorés).
2. **Analyse** de chaque offre (Crew « Job Intelligence ») : missions, exigences, mots-clés ATS pondérés. Les termes propres à
   l'employeur (directions, sites, programmes) sont mis à part : ils ne deviennent jamais des compétences du CV.
3. **Correspondance** avec ton profil, par règles explicites (la proximité de sens n'est jamais une preuve), quatre
   scores et une priorité.
4. **Dossier** lancé seul pour les offres qui respectent les règles de Réglages → CV automatiques (contrats, entreprises, périodes ; CAC 40 par défaut), à la demande pour les autres : plan de candidature, CV, lettre
   (Crews 2, 3 et 4), rendus en PDF et DOCX avec ou sans photo.
5. **10 tests ATS** calculés par le code sur les fichiers rendus, puis **boucle d'optimisation** (Crew 6) : au plus
   3 cycles, arrêt à 10/10 ou sans progrès, meilleur cycle retenu. Rapport ATS téléchargeable.
6. **Approbation** : notification, puis le dossier attend sans limite de temps (`ACIP_APPROVAL_WINDOW` pour fixer un délai) ; sans accord rien n'est envoyé. Valider fige
   les documents.
7. **Soumission dans Chrome** (profil dédié) : remplissage, envoi, lecture de la confirmation. CAPTCHA, connexion,
   consentement ou champ inconnu rendent la main. LinkedIn, Indeed et Glassdoor sont refusés par défaut ;
   `ACIP_ALLOW_RESTRICTED_SITES=true` les autorise (à tes risques, voir plus bas). Si l'offre
   demande un envoi par e-mail, le dossier part depuis ton SMTP.
8. **Suivi** : réponses, entretiens, historique ; **prérequis à maîtriser avant l'entretien**, avec cases à cocher et
   progression. **Mode laboratoire** : profil entièrement fictif pour étudier les tests ATS, jamais envoyé.

## Règle des faits

Écoles, formations, diplômes, niveau de diplôme, certifications, entreprises et dates sont **verrouillés** : le code
les insère depuis ton profil et bloque le dossier si un texte d'agent en invente. Compétences et missions sont libres
pour coller à l'offre ; chaque ajout est marqué « ajouté au CV, à confirmer » et passe en tête des prérequis.

## Architecture

```
Angular 22 ──REST──▶ Backend Spring Boot ──JDBC──▶ PostgreSQL 17 + pgvector
                         │   ▲                         (file des tâches, profil, offres, dossiers,
   IMAP, API publiques ◀─┘   │ tire les tâches          candidatures, notifications, événements)
                             │ (bail + jeton)
                       Worker Python (CrewAI) ──▶ Ollama local (qwen3.5:4b, qwen3.5, embeddinggemma)
                             └──▶ Chrome (Playwright, profil dédié) pour la soumission
```

Décisions : [`docs/adr/`](docs/adr/) (0001 à 0010). Exploitation, reprise et sauvegardes :
[`docs/exploitation.md`](docs/exploitation.md).

## Démarrer en local (Windows)

Prérequis : Java 25, Node 22.22 ou plus, Docker Desktop, [uv](https://docs.astral.sh/uv/), [Ollama](https://ollama.com),
Google Chrome.

```powershell
.\scripts\setup.ps1                     # crée .env avec des secrets aléatoires
docker compose up -d                    # PostgreSQL + pgvector sur 127.0.0.1:5433
ollama pull qwen3.5:4b; ollama pull qwen3.5; ollama pull embeddinggemma

cd backend;   .\mvnw.cmd spring-boot:run    # API sur http://127.0.0.1:8080
cd ai-engine; uv sync; uv run acip-worker   # worker IA
cd frontend;  npm ci; npm start             # interface sur http://127.0.0.1:5173
```

Ou en arrière-plan : `scripts\start-acip.ps1`, et au démarrage de Windows : `scripts\install-autostart.ps1`.

Réglages facultatifs dans `.env` (voir `.env.example`) : `ACIP_LBA_TOKEN` (clé La bonne alternance), `ACIP_IMAP_*`
(alertes e-mail), `ACIP_SMTP_*` et `ACIP_MAIL_TO` (notifications par e-mail), `ACIP_SUBMIT_*` (soumission),
`ACIP_AUTOPILOT`.

Pour essayer sans données personnelles : [`docs/demo/profil-fictif.txt`](docs/demo/profil-fictif.txt) et
[`docs/demo/photo-fictive.png`](docs/demo/photo-fictive.png), ou le mode laboratoire.

## Tests

```powershell
cd backend;   .\mvnw.cmd verify      # 65 tests, dont AcceptanceTests (critères A à O de bout en bout)
cd ai-engine; uv run pytest          # 73 tests (pipelines, Crews, tests ATS, Chrome sans affichage)
$env:ACIP_TEST_OLLAMA = "1"; uv run pytest tests/test_acceptance_p.py   # critère P sur Ollama réel
cd frontend;  npx ng test            # interface
```

La CI GitHub Actions lance les trois suites et vérifie qu'aucun secret n'est publié (gitleaks).

## Mesures sur le portable (i7-8665U, 16 Go, sans GPU)

| Étape | qwen3.5:4b | qwen3.5 (9B) |
|---|---|---|
| Analyse d'une offre | 4 à 5 min | 8 à 9 min |
| CV | 7 à 8 min | 12 min |
| Cycle d'optimisation | 6 à 12 min | non mesuré |

Chaîne complète réelle sur une offre anonymisée (collecte manuelle, dossier lancé par le pilote automatique) :
5/10 tests réussis à la génération, **9/10 après un cycle d'optimisation** (score 67 → 96), en 33 minutes.

## Données et confidentialité

- Profil, CV, photo, mails, base, sauvegardes, profil Chrome et `.env` restent hors du dépôt (`data/` et `.env`).
- Ton identité est masquée avant tout appel au modèle et remise par le code.
- Le backend n'écoute que sur `127.0.0.1` ; l'API du worker exige un jeton ; toute écriture sur l'API publique exige
  l'en-tête `X-Requested-By`.
- Conditions des plateformes : par défaut, pas de collecte ni de remplissage automatisés sur LinkedIn, Indeed et
  Glassdoor. `ACIP_ALLOW_RESTRICTED_SITES=true` lève ce refus pour un usage personnel ; leurs conditions
  l'interdisent, le site peut suspendre le compte utilisé. Sur ces trois sites seulement, `robots.txt` est alors
  ignoré ; il reste lu partout ailleurs. L'import d'une annonce par lien se fait alors dans le Chrome d'ACIP
  (fenêtre visible, tes connexions du profil `data/chrome-profile`) ; une vérification anti-robot ou une page de
  connexion attend que tu la valides toi-même, jamais contournée. Les alertes e-mail n'ouvrent pas Chrome.

## Ce qui reste

- Ollama peut tourner sur une VM distante (voir [docs/vm-ollama.md](docs/vm-ollama.md)) : ACIP la joint par un tunnel
  SSH (`OLLAMA_URL`, `OLLAMA_REMOTE_MEMORY_GB`), ouvert par `scripts\start-acip.ps1` et rouvert seul s'il tombe.
- Créer la clé La bonne alternance et les accès IMAP/SMTP : le code est testé sur des réponses au format publié et
  des e-mails d'exemple, pas encore sur tes comptes.
- Renseigner, entreprise par entreprise, l'ATS de celles qui publient par Greenhouse, Lever ou SmartRecruiters.
  Workday, SuccessFactors et Taleo n'ont pas d'accès public documenté.
- Vérifier la composition du CAC 40 (liste de 2025 chargée au départ).
