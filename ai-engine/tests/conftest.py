"""Faux Ollama et faux backend : aucun test n'appelle un vrai service."""

import json
from uuid import uuid4

import httpx
import pytest
import respx

from acip_ai.backend_client import BackendClient
from acip_ai.config import Settings
from acip_ai.ollama_client import OllamaClient

OLLAMA = "http://ollama.test"
BACKEND = "http://backend.test"
GB = 1024**3


def chat_stream(content: str, *, eval_count: int = 10, prompt_count: int = 20) -> httpx.Response:
    """Réponse en flux d'Ollama : un morceau de texte, puis le bilan final."""
    lines = [
        {"message": {"role": "assistant", "content": content}, "done": False},
        {
            "model": "qwen3.5",
            "message": {"role": "assistant", "content": ""},
            "done": True,
            "prompt_eval_count": prompt_count,
            "prompt_eval_duration": 500_000_000,
            "eval_count": eval_count,
            "eval_duration": 2_000_000_000,
            "load_duration": 100_000_000,
        },
    ]
    return httpx.Response(200, content="\n".join(json.dumps(line) for line in lines).encode())


def leased_task(task_type: str = "llm.ping", payload: dict | None = None) -> dict:
    return {
        "id": str(uuid4()),
        "type": task_type,
        "payload": payload or {"role": "extraction"},
        "priority": 0,
        "attempt": 1,
        "maxAttempts": 5,
        "leaseToken": str(uuid4()),
        "leaseExpiresAt": "2026-12-16T10:52:07Z",
    }


@pytest.fixture
def mock() -> respx.MockRouter:
    with respx.mock(assert_all_called=False) as router:
        router.get(f"{OLLAMA}/api/version").respond(json={"version": "0.40.22"})
        router.get(f"{OLLAMA}/api/tags").respond(
            json={
                "models": [
                    {
                        "name": "qwen3.5:latest",
                        "digest": "56671c2ab938aa",
                        "size": 6 * GB,
                        "details": {
                            "family": "qwen35",
                            "parameter_size": "9.0B",
                            "quantization_level": "Q4_K_M",
                        },
                    },
                    {"name": "llama3.2:latest", "digest": "a80c4f17acd5bb", "size": 2 * GB, "details": {}},
                ]
            }
        )
        router.get(f"{OLLAMA}/api/ps").respond(json={"models": []})
        router.post(f"{OLLAMA}/api/show").respond(
            json={"capabilities": ["completion", "tools"], "model_info": {"qwen35.context_length": 262144}}
        )
        router.get(f"{BACKEND}/internal/model-routes").respond(
            json=[{"role": "extraction", "model": "qwen3.5", "options": {"think": False}}]
        )
        router.put(f"{BACKEND}/internal/models/inventory").respond(204)
        yield router


@pytest.fixture
def ollama() -> OllamaClient:
    return OllamaClient(OLLAMA, httpx.Client(base_url=OLLAMA))


@pytest.fixture
def backend() -> BackendClient:
    return BackendClient(BACKEND, "jeton", httpx.Client(base_url=BACKEND))


@pytest.fixture
def settings() -> Settings:
    return Settings(acip_backend_url=BACKEND, ollama_url=OLLAMA, acip_worker_token="jeton", _env_file=None)
