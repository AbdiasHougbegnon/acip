"""Client minimal de l'API native d'Ollama, avec les mesures nécessaires au banc d'essai."""

import json
import time
from dataclasses import dataclass, field
from typing import Any

import httpx

NS_PER_MS = 1_000_000


class OllamaUnavailable(RuntimeError):
    """Ollama ne répond pas : la tâche doit attendre, pas échouer."""


@dataclass(frozen=True)
class InstalledModel:
    name: str
    digest: str
    size_bytes: int
    family: str | None
    parameter_size: str | None
    quantization: str | None


@dataclass(frozen=True)
class LoadedModel:
    name: str
    size_bytes: int


@dataclass(frozen=True)
class ChatResult:
    content: str
    model: str
    prompt_tokens: int | None
    output_tokens: int | None
    prompt_eval_ms: int | None
    eval_ms: int | None
    load_ms: int | None
    total_ms: int
    ttft_ms: int | None

    @property
    def output_tokens_per_second(self) -> float | None:
        if not self.output_tokens or not self.eval_ms:
            return None
        return round(self.output_tokens / (self.eval_ms / 1000), 2)

    @property
    def prompt_tokens_per_second(self) -> float | None:
        if not self.prompt_tokens or not self.prompt_eval_ms:
            return None
        return round(self.prompt_tokens / (self.prompt_eval_ms / 1000), 2)


@dataclass(frozen=True)
class EmbedResult:
    vectors: list[list[float]]
    total_ms: int
    load_ms: int | None = None
    prompt_tokens: int | None = None
    extra: dict[str, Any] = field(default_factory=dict)


def _ms(value: int | None) -> int | None:
    return None if value is None else value // NS_PER_MS


class OllamaClient:
    def __init__(
        self,
        base_url: str,
        client: httpx.Client | None = None,
        *,
        fixed_ctx: int | None = None,
        num_thread: int | None = None,
        keep_alive: str | None = None,
    ) -> None:
        # Ollama recharge le modèle dès que num_ctx change, et perd alors le début de prompt déjà lu. Sur une VM qui a
        # la mémoire, toutes les étapes demandent donc la même taille.
        self._fixed_ctx, self._num_thread, self._keep_alive = fixed_ctx, num_thread, keep_alive
        self._http = client or httpx.Client(
            base_url=base_url, timeout=httpx.Timeout(connect=5.0, read=900.0, write=30.0, pool=5.0)
        )

    def close(self) -> None:
        self._http.close()

    def _get(self, path: str) -> Any:
        try:
            response = self._http.get(path)
        except httpx.TransportError as exc:
            raise OllamaUnavailable(f"Ollama injoignable : {exc}") from exc
        response.raise_for_status()
        return response.json()

    def version(self) -> str:
        return self._get("/api/version")["version"]

    def is_available(self) -> bool:
        try:
            self.version()
        except (OllamaUnavailable, httpx.HTTPError):
            return False
        return True

    def installed(self) -> list[InstalledModel]:
        models = []
        for m in self._get("/api/tags").get("models", []):
            details = m.get("details") or {}
            models.append(
                InstalledModel(
                    name=m["name"],
                    digest=m.get("digest", ""),
                    size_bytes=int(m.get("size", 0)),
                    family=details.get("family"),
                    parameter_size=details.get("parameter_size"),
                    quantization=details.get("quantization_level"),
                )
            )
        return models

    def loaded(self) -> list[LoadedModel]:
        return [
            LoadedModel(name=m["name"], size_bytes=int(m.get("size", 0)))
            for m in self._get("/api/ps").get("models", [])
        ]

    def show(self, name: str) -> dict[str, Any]:
        try:
            response = self._http.post("/api/show", json={"model": name})
        except httpx.TransportError as exc:
            raise OllamaUnavailable(f"Ollama injoignable : {exc}") from exc
        response.raise_for_status()
        return response.json()

    def chat(
        self,
        model: str,
        messages: list[dict[str, str]],
        *,
        schema: dict[str, Any] | None = None,
        options: dict[str, Any] | None = None,
        think: bool | None = None,
        keep_alive: str = "10m",
    ) -> ChatResult:
        """Appel en flux pour mesurer le délai du premier token ; renvoie le texte complet et les compteurs."""
        body: dict[str, Any] = {
            "model": model,
            "messages": messages,
            "stream": True,
            "keep_alive": self._keep_alive or keep_alive,
        }
        if schema is not None:
            body["format"] = schema
        options = dict(options or {})
        if self._fixed_ctx:
            asked = int(options.get("num_ctx") or 0)
            options["num_ctx"] = self._fixed_ctx if asked <= self._fixed_ctx else max(asked, 24_576)
        if self._num_thread:
            options["num_thread"] = self._num_thread
        if options:
            body["options"] = options
        if think is not None:
            body["think"] = think

        started = time.perf_counter()
        ttft_ms: int | None = None
        parts: list[str] = []
        final: dict[str, Any] = {}
        try:
            with self._http.stream("POST", "/api/chat", json=body) as response:
                if response.status_code >= 400:
                    response.read()
                    raise httpx.HTTPStatusError(
                        f"Ollama {response.status_code} : {response.text[:500]}",
                        request=response.request,
                        response=response,
                    )
                for line in response.iter_lines():
                    if not line:
                        continue
                    chunk = json.loads(line)
                    if "error" in chunk:
                        raise RuntimeError(f"Ollama : {chunk['error']}")
                    piece = (chunk.get("message") or {}).get("content", "")
                    if piece:
                        if ttft_ms is None:
                            ttft_ms = int((time.perf_counter() - started) * 1000)
                        parts.append(piece)
                    if chunk.get("done"):
                        final = chunk
        except httpx.TransportError as exc:
            raise OllamaUnavailable(f"Ollama injoignable : {exc}") from exc

        return ChatResult(
            content="".join(parts),
            model=final.get("model", model),
            prompt_tokens=final.get("prompt_eval_count"),
            output_tokens=final.get("eval_count"),
            prompt_eval_ms=_ms(final.get("prompt_eval_duration")),
            eval_ms=_ms(final.get("eval_duration")),
            load_ms=_ms(final.get("load_duration")),
            total_ms=int((time.perf_counter() - started) * 1000),
            ttft_ms=ttft_ms,
        )

    def embed(self, model: str, inputs: list[str], keep_alive: str = "10m") -> EmbedResult:
        started = time.perf_counter()
        body: dict[str, Any] = {
            "model": model,
            "input": inputs,
            "keep_alive": self._keep_alive or keep_alive,
        }
        if self._num_thread:
            # Sans cette limite, l'embedding réclame tous les processeurs pendant qu'une analyse tourne : 115 s au
            # lieu de 3 (mesuré le 22/12/2026).
            body["options"] = {"num_thread": self._num_thread}
        try:
            response = self._http.post("/api/embed", json=body)
        except httpx.TransportError as exc:
            raise OllamaUnavailable(f"Ollama injoignable : {exc}") from exc
        response.raise_for_status()
        data = response.json()
        return EmbedResult(
            vectors=data["embeddings"],
            total_ms=int((time.perf_counter() - started) * 1000),
            load_ms=_ms(data.get("load_duration")),
            prompt_tokens=data.get("prompt_eval_count"),
        )


def context_length(show: dict[str, Any]) -> int | None:
    """La longueur de contexte native est dans model_info, sous une clé préfixée par l'architecture."""
    for key, value in (show.get("model_info") or {}).items():
        if key.endswith(".context_length") and isinstance(value, int):
            return value
    return None


def same_model(a: str, b: str) -> bool:
    """« qwen3.5 » et « qwen3.5:latest » désignent le même modèle."""

    def canonical(name: str) -> str:
        return name if ":" in name else f"{name}:latest"

    return canonical(a) == canonical(b)
