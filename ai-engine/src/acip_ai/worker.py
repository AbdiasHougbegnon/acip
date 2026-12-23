"""Boucle du worker : bail → exécution → résultat, avec battement de cœur et reprise si Ollama tombe."""

import contextlib
import logging
import threading
import time
from collections.abc import Callable
from uuid import UUID

import httpx

from .backend_client import BackendClient, BackendUnavailable, LeaseLost
from .config import Settings
from .contracts import LeasedTask, ModelInventoryItem
from .llm import PipelineError, TaskContext
from .ollama_client import OllamaClient, OllamaUnavailable, context_length
from .pipelines import Pipeline
from .resources import InsufficientMemory, MemoryGuard

log = logging.getLogger("acip.worker")

SUBMIT_TYPE = "application.submit"
# Tâches qui pilotent Chrome et n'utilisent aucun modèle : voie séparée, jamais derrière un CV en cours.
OFFER_TYPES = ("offer.analyze", "match.compute")
CHROME_TYPES = (SUBMIT_TYPE, "offer.fetch")
MEMORY_RETRY_DELAY_S = 300
OLLAMA_RETRY_DELAY_S = 60


class Heartbeat:
    """Prolonge le bail pendant une longue génération. Si le bail est perdu, le résultat sera abandonné."""

    def __init__(self, backend: BackendClient, task_id: UUID, lease_token: UUID, interval_s: float) -> None:
        self._backend, self._task_id, self._token, self._interval = backend, task_id, lease_token, interval_s
        self._stop = threading.Event()
        self.lost = False
        self._thread = threading.Thread(target=self._run, name="heartbeat", daemon=True)

    def _run(self) -> None:
        while not self._stop.wait(self._interval):
            try:
                self._backend.heartbeat(self._task_id, self._token)
            except LeaseLost:
                log.warning("Bail perdu pour la tâche %s", self._task_id)
                self.lost = True
                return
            except (BackendUnavailable, httpx.HTTPError) as exc:
                log.warning("Battement de cœur impossible : %s", exc)

    def __enter__(self) -> "Heartbeat":
        self._thread.start()
        return self

    def __exit__(self, *exc: object) -> None:
        self._stop.set()
        self._thread.join(timeout=5)


class Worker:
    def __init__(
        self,
        settings: Settings,
        backend: BackendClient,
        ollama: OllamaClient,
        pipelines: dict[str, Pipeline],
        guard: MemoryGuard,
        sleep: Callable[[float], None] = time.sleep,
        lane: str = "ai",
    ) -> None:
        self.settings = settings
        self.lane = lane
        self.backend = backend
        self.ollama = ollama
        self.pipelines = pipelines
        self.guard = guard
        self._sleep = sleep
        self._last_inventory = 0.0
        self._ollama_backoff = 10.0
        # Voie « submit » : l'envoi dans Chrome n'utilise aucun modèle, il ne doit pas attendre un CV en cours.
        # Voies « offers » et « cv » (Ollama distant) : elles emploient deux modèles différents, que la VM fait tourner
        # ensemble presque aussi vite que séparément. L'analyse des offres n'attend plus la fin d'un CV, ni l'inverse.
        self.types = [
            t
            for t in pipelines
            if (lane == "submit") == (t in CHROME_TYPES)
            and (lane not in ("offers", "cv") or (lane == "offers") == (t in OFFER_TYPES))
        ]
        self.worker_id = settings.acip_worker_id + ("" if lane in ("ai", "cv") else f"-{lane}")

    # --- boucle -------------------------------------------------------------------------------------------

    def run_forever(self, stop: threading.Event) -> None:
        log.info("Worker %s démarré, types : %s", self.worker_id, ", ".join(self.types))
        while not stop.is_set():
            try:
                worked = self.run_once()
            except BackendUnavailable as exc:
                log.warning("Backend injoignable (%s), nouvel essai dans 10 s", exc)
                worked = False
                self._sleep(10)
            if not worked:
                stop.wait(self.settings.poll_interval_s)

    def run_once(self) -> bool:
        """Traite au plus une tâche. Renvoie vrai si une tâche a été traitée."""
        if self.lane != "submit" and not self.ollama.is_available():
            log.warning(
                "Ollama indisponible : aucune tâche prise, nouvel essai dans %.0f s", self._ollama_backoff
            )
            self._sleep(self._ollama_backoff)
            self._ollama_backoff = min(self._ollama_backoff * 2, self.settings.ollama_retry_max_s)
            return False
        self._ollama_backoff = 10.0
        if self.lane in ("ai", "cv"):
            self.maybe_report_inventory()
        task = self.backend.lease(self.worker_id, self.types)
        if task is None:
            return False
        self.process(task)
        return True

    # --- une tâche ----------------------------------------------------------------------------------------

    def process(self, task: LeasedTask) -> None:
        log.info("Tâche %s (%s), tentative %d/%d", task.id, task.type, task.attempt, task.max_attempts)
        ctx = TaskContext(
            ollama=self.ollama,
            guard=self.guard,
            routes={r.role: r for r in self.backend.model_routes()},
            report_benchmarks=self.backend.report_benchmarks,
            download=self.backend.download,
        )
        with Heartbeat(self.backend, task.id, task.lease_token, self.settings.heartbeat_interval_s) as beat:
            try:
                outcome = self.pipelines[task.type](task, ctx)
            except InsufficientMemory as exc:
                self._release(task, MEMORY_RETRY_DELAY_S, str(exc))
                return
            except OllamaUnavailable as exc:
                self._release(task, OLLAMA_RETRY_DELAY_S, str(exc))
                return
            except PipelineError as exc:
                self._fail(task, str(exc), exc.retryable, exc.run)
                return
            except Exception as exc:
                log.exception("Erreur inattendue sur la tâche %s", task.id)
                self._fail(task, f"{type(exc).__name__} : {exc}", True, None)
                return
        if beat.lost:
            log.warning("Résultat de la tâche %s abandonné : bail perdu pendant le traitement", task.id)
            return
        try:
            self.backend.complete(task.id, task.lease_token, outcome.result, outcome.run)
            log.info("Tâche %s terminée en %d ms", task.id, outcome.run.duration_ms)
        except LeaseLost:
            log.warning("Résultat de la tâche %s refusé : bail expiré entre-temps", task.id)

    def _release(self, task: LeasedTask, delay: int, reason: str) -> None:
        log.warning("Tâche %s rendue pour %d s : %s", task.id, delay, reason)
        with contextlib.suppress(LeaseLost):
            self.backend.release(task.id, task.lease_token, delay, reason)

    def _fail(self, task: LeasedTask, error: str, retryable: bool, run) -> None:
        log.error("Tâche %s en échec (%s) : %s", task.id, "réessai" if retryable else "définitif", error)
        with contextlib.suppress(LeaseLost):
            self.backend.fail(task.id, task.lease_token, error, retryable, run)

    # --- inventaire ---------------------------------------------------------------------------------------

    def maybe_report_inventory(self) -> None:
        now = time.monotonic()
        if self._last_inventory and now - self._last_inventory < self.settings.inventory_interval_s:
            return
        try:
            self.backend.report_inventory(build_inventory(self.ollama))
            self._last_inventory = now
        except (OllamaUnavailable, httpx.HTTPError) as exc:
            log.warning("Inventaire des modèles non envoyé : %s", exc)


def build_inventory(ollama: OllamaClient) -> list[ModelInventoryItem]:
    loaded = {m.name for m in ollama.loaded()}
    items = []
    for model in ollama.installed():
        show = ollama.show(model.name)
        items.append(
            ModelInventoryItem(
                name=model.name,
                digest=model.digest,
                size_bytes=model.size_bytes,
                parameter_size=model.parameter_size,
                quantization=model.quantization,
                family=model.family,
                capabilities=list(show.get("capabilities") or []),
                context_length=context_length(show),
                loaded=model.name in loaded,
            )
        )
    return items
