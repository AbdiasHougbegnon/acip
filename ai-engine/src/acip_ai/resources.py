"""Garde-fou mémoire : ne jamais charger un modèle que la machine ne peut pas tenir (§7–8 du dossier)."""

import json
import logging
import platform
from collections.abc import Callable
from pathlib import Path
from typing import Any

import psutil

from .ollama_client import OllamaClient, same_model

GB = 1024**3

log = logging.getLogger("acip.memory")


def _canonical(name: str) -> str:
    return name if ":" in name else f"{name}:latest"


class InsufficientMemory(RuntimeError):
    """Pas assez de RAM pour charger le modèle : la tâche est rendue et réessayée plus tard."""


class ObservedMemory:
    """Mémoire réellement occupée par chaque modèle une fois chargé, telle qu'Ollama la rapporte (/api/ps).

    La taille sur disque surestime souvent ce besoin (projecteur vision, contexte réduit) : on retient la mesure
    réelle dès qu'elle existe. Conservée dans data/ (hors du dépôt) pour survivre aux redémarrages.
    """

    def __init__(self, path: Path | None = None) -> None:
        self._path = path
        self._sizes: dict[str, int] = {}
        if path and path.exists():
            try:
                self._sizes = {k: int(v) for k, v in json.loads(path.read_text(encoding="utf-8")).items()}
            except (ValueError, OSError) as exc:
                log.warning("Mémoire observée illisible (%s), repartie de zéro", exc)

    def get(self, model: str) -> int | None:
        return self._sizes.get(_canonical(model))

    def record(self, model: str, size_bytes: int) -> None:
        key = _canonical(model)
        if size_bytes <= 0 or self._sizes.get(key) == size_bytes:
            return
        self._sizes[key] = size_bytes
        if self._path:
            self._path.parent.mkdir(parents=True, exist_ok=True)
            self._path.write_text(json.dumps(self._sizes, indent=2, sort_keys=True), encoding="utf-8")


class MemoryGuard:
    def __init__(
        self,
        ollama: OllamaClient,
        margin_gb: float = 1.5,
        available_bytes: Callable[[], int] = lambda: psutil.virtual_memory().available,
        observed: ObservedMemory | None = None,
    ) -> None:
        self._ollama = ollama
        self._margin = int(margin_gb * GB)
        self._available = available_bytes
        self.observed = observed or ObservedMemory()

    def check(self, model: str) -> None:
        """Lève InsufficientMemory si le modèle n'est pas chargé et ne tiendrait pas en mémoire.

        Ollama ne garde qu'un modèle à la fois (OLLAMA_MAX_LOADED_MODELS=1) : la mémoire des modèles déjà
        chargés sera libérée et compte donc comme disponible.
        """
        loaded = self._ollama.loaded()
        for m in loaded:
            self.observed.record(m.name, m.size_bytes)
        if any(same_model(m.name, model) for m in loaded):
            return
        installed = {m.name: m for m in self._ollama.installed()}
        target = next((m for name, m in installed.items() if same_model(name, model)), None)
        if target is None:
            raise InsufficientMemory(f"Modèle {model} non installé dans Ollama")
        footprint = self.observed.get(target.name) or target.size_bytes
        freeable = sum(m.size_bytes for m in loaded)
        available = self._available() + freeable
        required = footprint + self._margin
        if available < required:
            raise InsufficientMemory(
                f"Mémoire insuffisante pour {model} : {available / GB:.1f} Go disponibles, "
                f"{required / GB:.1f} Go nécessaires"
            )

    def note_loaded(self) -> None:
        """À appeler après un appel au modèle : mémorise sa taille réelle en mémoire."""
        for m in self._ollama.loaded():
            self.observed.record(m.name, m.size_bytes)


def machine_info() -> dict[str, Any]:
    memory = psutil.virtual_memory()
    return {
        "os": platform.platform(),
        "cpu": platform.processor() or platform.machine(),
        "cores": psutil.cpu_count(logical=False),
        "threads": psutil.cpu_count(logical=True),
        "ramGb": round(memory.total / GB, 1),
    }
