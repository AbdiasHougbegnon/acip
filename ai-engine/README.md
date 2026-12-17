# acip-ai — worker IA

Processus sans état : il tire une tâche au backend (`/internal/ai-tasks/lease`), l'exécute avec Ollama, puis rend
un résultat validé. Il n'a accès ni à la base, ni à Internet, ni à aucun secret autre que son jeton.

```powershell
uv sync
uv run acip-worker          # boucle du worker
uv run acip-bench           # banc d'essai des modèles, affiché dans le terminal
uv run pytest               # tests (Ollama et backend simulés)
```

La configuration vient du fichier `.env` à la racine du dépôt (voir `.env.example`).
