"""Branche CrewAI sur le client Ollama du worker plutôt que sur un fournisseur générique.

Ainsi chaque appel d'un agent passe par les mêmes garde-fous que le reste du worker : garde-fou mémoire avant de
charger le modèle, « think » coupé pour qwen3.5, contexte dimensionné, schéma JSON imposé quand la tâche attend une
sortie structurée (toutes les clés exigées), et compteurs de tokens additionnés pour le journal des exécutions.
"""

from typing import Any

from crewai import BaseLLM
from pydantic import BaseModel, PrivateAttr

from ..contracts import ModelRoute
from ..llm import TaskContext, require_all_keys, split_options
from ..ollama_client import ChatResult


class OllamaCrewLLM(BaseLLM):
    """LLM CrewAI qui délègue à OllamaClient. Une instance par exécution de Crew (compteurs propres)."""

    _ctx: TaskContext = PrivateAttr()
    _route: ModelRoute = PrivateAttr()
    _extra: dict[str, Any] = PrivateAttr(default_factory=dict)
    _calls: list[ChatResult] = PrivateAttr(default_factory=list)

    @classmethod
    def for_route(cls, ctx: TaskContext, route: ModelRoute, **extra_options: Any) -> "OllamaCrewLLM":
        llm = cls(model=route.model, temperature=0)
        llm._ctx = ctx
        llm._route = route
        llm._extra = extra_options
        return llm

    @property
    def calls(self) -> list[ChatResult]:
        return self._calls

    def call(
        self,
        messages: Any,
        tools: list[dict[str, Any]] | None = None,
        callbacks: list[Any] | None = None,
        available_functions: dict[str, Any] | None = None,
        from_task: Any = None,
        from_agent: Any = None,
        response_model: type[BaseModel] | None = None,
    ) -> str:
        conversation = (
            [{"role": "user", "content": messages}] if isinstance(messages, str) else list(messages)
        )
        conversation = [{"role": m["role"], "content": str(m.get("content") or "")} for m in conversation]
        output = response_model or getattr(from_task, "output_pydantic", None)
        schema = require_all_keys(output.model_json_schema()) if output is not None else None
        options, think = split_options(self._route)
        options = {**options, "temperature": 0, **self._extra}
        self._ctx.guard.check(self._route.model)
        chat = self._ctx.ollama.chat(
            self._route.model, conversation, schema=schema, options=options, think=think
        )
        self._ctx.guard.note_loaded()
        self._calls.append(chat)
        return chat.content

    def supports_function_calling(self) -> bool:
        return False

    def supports_stop_words(self) -> bool:
        return False

    def get_context_window_size(self) -> int:
        return int(self._extra.get("num_ctx", 8192))
