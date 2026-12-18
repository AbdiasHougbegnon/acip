"""Appels LLM à sortie structurée : schéma JSON imposé à Ollama, validation Pydantic, réessais bornés."""

import copy
from dataclasses import dataclass
from datetime import UTC, datetime
from typing import Any

from pydantic import BaseModel, ValidationError

from .contracts import LeasedTask, ModelRoute, RunMetadata
from .ollama_client import ChatResult, OllamaClient
from .resources import MemoryGuard


class PipelineError(RuntimeError):
    """Échec d'une tâche. retryable=False envoie directement la tâche en file des échecs."""

    def __init__(self, message: str, *, retryable: bool = True, run: RunMetadata | None = None) -> None:
        super().__init__(message)
        self.retryable = retryable
        self.run = run


@dataclass(frozen=True)
class Outcome:
    result: dict[str, Any]
    run: RunMetadata


@dataclass
class TaskContext:
    ollama: OllamaClient
    guard: MemoryGuard
    routes: dict[str, ModelRoute]
    report_benchmarks: Any = None
    download: Any = None

    def route(self, role: str) -> ModelRoute:
        route = self.routes.get(role)
        if route is None:
            raise PipelineError(f"Aucun modèle configuré pour le rôle « {role} »", retryable=False)
        return route


def run_metadata(
    started_at: datetime, chat: ChatResult | None, prompt_version: str, model: str
) -> RunMetadata:
    elapsed = int((datetime.now(UTC) - started_at).total_seconds() * 1000)
    return RunMetadata(
        model=model,
        prompt_version=prompt_version,
        started_at=started_at,
        duration_ms=max(elapsed, 0),
        prompt_tokens=chat.prompt_tokens if chat else None,
        output_tokens=chat.output_tokens if chat else None,
    )


def split_options(route: ModelRoute) -> tuple[dict[str, Any], bool | None]:
    """« think » est un paramètre de requête Ollama, pas une option du modèle."""
    options = {k: v for k, v in route.options.items() if k != "think"}
    think = route.options.get("think")
    return options, think if isinstance(think, bool) else None


def require_all_keys(schema: dict[str, Any]) -> dict[str, Any]:
    """Rend chaque clé obligatoire dans le schéma envoyé à Ollama (les valeurs restent nullables).

    Mesuré le 17/12/2026 avec qwen3.5 : quand les clés sont facultatives, le modèle omet la plupart des champs et
    rend un profil presque vide ; quand chaque clé est exigée, il les remplit à partir du texte. La validation
    Pydantic, elle, garde les valeurs par défaut du modèle.
    """
    strict = copy.deepcopy(schema)

    def walk(node: Any) -> None:
        if isinstance(node, dict):
            if node.get("type") == "object" and "properties" in node:
                node["required"] = list(node["properties"])
            for value in node.values():
                walk(value)
        elif isinstance(node, list):
            for value in node:
                walk(value)

    walk(strict)
    return strict


def generate_structured[T: BaseModel](
    ctx: TaskContext,
    route: ModelRoute,
    messages: list[dict[str, str]],
    output: type[T],
    *,
    max_attempts: int = 3,
    extra_options: dict[str, Any] | None = None,
) -> tuple[T, ChatResult]:
    ctx.guard.check(route.model)
    options, think = split_options(route)
    if extra_options:
        options = {**options, **extra_options}
    schema = require_all_keys(output.model_json_schema())
    conversation = list(messages)
    last_error = ""
    for _ in range(max_attempts):
        chat = ctx.ollama.chat(route.model, conversation, schema=schema, options=options, think=think)
        ctx.guard.note_loaded()
        try:
            return output.model_validate_json(chat.content), chat
        except ValidationError as exc:
            last_error = exc.errors()[0].get("msg", str(exc)) if exc.errors() else str(exc)
            conversation = [
                *conversation,
                {"role": "assistant", "content": chat.content},
                {
                    "role": "user",
                    "content": f"Ta réponse ne respecte pas le schéma JSON ({last_error}). "
                    "Réponds uniquement avec un JSON valide.",
                },
            ]
    raise PipelineError(f"Sortie invalide après {max_attempts} essais : {last_error}", retryable=True)


def task_payload(task: LeasedTask) -> dict[str, Any]:
    return task.payload or {}
