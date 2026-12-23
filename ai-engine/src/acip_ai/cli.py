"""Points d'entrée : acip-worker (boucle) et acip-bench (banc d'essai affiché dans le terminal)."""

import argparse
import logging
import signal
import sys
import threading

from .backend_client import BackendClient, BackendUnavailable
from .config import REPO_ROOT, Settings
from .contracts import ModelBenchmarkResult, ModelRoute
from .llm import TaskContext
from .ollama_client import OllamaClient
from .pipelines import PIPELINES
from .pipelines.benchmark import DEFAULT_EMBEDDING_CANDIDATES, run_benchmark
from .resources import MemoryGuard, ObservedMemory
from .worker import Worker

# Mémoire réellement occupée par les modèles, mesurée sur cette machine (data/ est hors du dépôt).
OBSERVED_MEMORY_FILE = REPO_ROOT / "data" / "model-memory.json"


def _guard(ollama: OllamaClient, settings: Settings) -> MemoryGuard:
    observed = ObservedMemory(OBSERVED_MEMORY_FILE)
    if settings.ollama_remote_memory_gb:
        return MemoryGuard(
            ollama,
            settings.memory_margin_gb,
            available_bytes=remote_available(ollama, settings),
            observed=ObservedMemory(OBSERVED_MEMORY_FILE.with_name("model-memory-remote.json")),
        )
    return MemoryGuard(ollama, settings.memory_margin_gb, observed=observed)


def remote_available(ollama: OllamaClient, settings: Settings):
    """Mémoire libre sur la machine d'Ollama distant : sa capacité déclarée moins les modèles qu'elle a chargés."""
    capacity = int((settings.ollama_remote_memory_gb or 0) * 1024**3)
    return lambda: max(0, capacity - sum(m.size_bytes for m in ollama.loaded()))


# Routage par défaut si le backend est arrêté (identique à la migration V2 du backend).
FALLBACK_ROUTES = [
    ModelRoute(role="classification", model="llama3.2"),
    # qwen3.5:4b : deux fois plus rapide que le 9B sur ce portable, qualité jugée équivalente (17/12/2026).
    *(
        ModelRoute(role=role, model="qwen3.5:4b", options={"think": False})
        for role in ("analyse_offre", "strategie_expert", "redaction_cv")
    ),
    *(
        ModelRoute(role=role, model="qwen3.5", options={"think": False})
        for role in ("extraction", "matching_explication", "redaction_lettre")
    ),
    ModelRoute(role="relecture", model="qwen3.5", options={"think": False, "temperature": 0}),
    ModelRoute(role="embeddings", model="embeddinggemma"),
]


def _logging() -> None:
    logging.basicConfig(level=logging.INFO, format="%(asctime)s %(levelname)s %(name)s : %(message)s")


def _ollama(settings: Settings) -> OllamaClient:
    if not settings.ollama_remote_memory_gb:
        return OllamaClient(settings.ollama_url, num_thread=settings.ollama_num_thread)
    return OllamaClient(
        settings.ollama_url,
        fixed_ctx=settings.ollama_remote_ctx,
        num_thread=settings.ollama_num_thread,
        keep_alive="24h",
    )


def worker_main() -> None:
    _logging()
    settings = Settings()
    if not settings.acip_worker_token.get_secret_value():
        sys.exit("ACIP_WORKER_TOKEN manquant : lance scripts/setup.ps1 pour créer .env.")
    ollama = _ollama(settings)
    backend = BackendClient(settings.acip_backend_url, settings.acip_worker_token.get_secret_value())
    guard = _guard(ollama, settings)
    parallel = bool(
        settings.ollama_remote_memory_gb
    )  # un PC sans carte graphique ne porte qu'un modèle à la fois
    worker = Worker(settings, backend, ollama, PIPELINES, guard, lane="cv" if parallel else "ai")
    # Voie séparée pour l'envoi dans Chrome : « Valider » ne doit pas attendre la fin d'un CV en cours.
    submit_lane = Worker(settings, backend, ollama, PIPELINES, guard, lane="submit")
    stop = threading.Event()
    signal.signal(signal.SIGINT, lambda *_: stop.set())
    signal.signal(signal.SIGTERM, lambda *_: stop.set())
    threading.Thread(target=submit_lane.run_forever, args=(stop,), name="submit-lane", daemon=True).start()
    if parallel:
        offers_lane = Worker(settings, backend, ollama, PIPELINES, guard, lane="offers")
        threading.Thread(
            target=offers_lane.run_forever, args=(stop,), name="offers-lane", daemon=True
        ).start()
    worker.run_forever(stop)


def _print(result: ModelBenchmarkResult) -> None:
    status = "OK " if result.passed else "KO "
    tps = f"{result.output_tokens_per_second:6.1f} tok/s" if result.output_tokens_per_second else " " * 11
    ptps = f"{result.prompt_tokens_per_second:7.1f} tok/s prompt" if result.prompt_tokens_per_second else ""
    ttft = f"1er token {result.ttft_ms / 1000:5.1f} s" if result.ttft_ms else ""
    print(
        f"{status} {result.role:22} {result.model:24} {tps} {ttft:18} total {result.total_ms / 1000:6.1f} s "
        f"{ptps}  {result.notes or ''}",
        flush=True,
    )


def bench_main() -> None:
    _logging()
    parser = argparse.ArgumentParser(description="Banc d'essai des modèles Ollama sur cette machine.")
    parser.add_argument("--roles", nargs="*", help="Rôles à mesurer (défaut : tous, embeddings compris)")
    parser.add_argument("--embeddings", nargs="*", default=DEFAULT_EMBEDDING_CANDIDATES)
    parser.add_argument("--post", action="store_true", help="Envoyer les mesures au backend")
    args = parser.parse_args()

    settings = Settings()
    ollama = _ollama(settings)
    backend = BackendClient(settings.acip_backend_url, settings.acip_worker_token.get_secret_value())
    try:
        routes = backend.model_routes()
    except (BackendUnavailable, Exception) as exc:
        print(f"Backend indisponible ({exc}) : routage par défaut utilisé.", flush=True)
        routes = FALLBACK_ROUTES
    ctx = TaskContext(
        ollama=ollama,
        guard=_guard(ollama, settings),
        routes={r.role: r for r in routes},
    )
    results = run_benchmark(ctx, args.roles, args.embeddings, on_result=_print)
    if args.post:
        backend.report_benchmarks(results)
        print(f"{len(results)} mesures envoyées au backend.")
