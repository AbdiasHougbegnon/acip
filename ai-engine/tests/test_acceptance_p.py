"""Critère P : l'inférence tourne sur Ollama local, sans API externe. Lancé seulement avec ACIP_TEST_OLLAMA=1
(il charge un modèle) : `ACIP_TEST_OLLAMA=1 uv run pytest tests/test_acceptance_p.py`."""

import os

import httpx
import pytest

from acip_ai.ollama_client import OllamaClient

pytestmark = pytest.mark.skipif(
    os.environ.get("ACIP_TEST_OLLAMA") != "1", reason="Ollama réel : ACIP_TEST_OLLAMA=1"
)


def test_acceptanceP_local_embeddings_and_generation() -> None:
    base = os.environ.get("OLLAMA_URL", "http://127.0.0.1:11434")
    assert httpx.URL(base).host in ("127.0.0.1", "localhost"), "l'inférence doit rester locale"
    client = OllamaClient(base, httpx.Client(base_url=base, timeout=600))
    vectors = client.embed(
        "embeddinggemma", ["Administration de serveurs Linux", "Scripts Bash"], keep_alive="0"
    ).vectors
    assert len(vectors) == 2 and len(vectors[0]) > 100
    chat = client.chat(
        "qwen3.5:4b",
        [{"role": "user", "content": "Réponds seulement par le mot : prêt"}],
        options={"num_predict": 8, "temperature": 0},
        think=False,
        keep_alive="0",
    )
    assert chat.content.strip()
