"""Configuration du worker, lue depuis l'environnement puis depuis le .env à la racine du dépôt."""

from pathlib import Path

from pydantic import SecretStr
from pydantic_settings import BaseSettings, SettingsConfigDict

REPO_ROOT = Path(__file__).resolve().parents[3]


class Settings(BaseSettings):
    model_config = SettingsConfigDict(env_file=REPO_ROOT / ".env", env_file_encoding="utf-8", extra="ignore")

    acip_backend_url: str = "http://127.0.0.1:8080"
    acip_worker_token: SecretStr = SecretStr("")
    acip_worker_id: str = "worker-1"
    ollama_url: str = "http://127.0.0.1:11434"

    poll_interval_s: float = 5.0
    heartbeat_interval_s: float = 120.0
    inventory_interval_s: float = 600.0
    ollama_retry_max_s: float = 300.0
    memory_margin_gb: float = 1.5
    # Ollama distant (VM joignable par un tunnel SSH) : mémoire dont il dispose là-bas, en Go. Quand elle est
    # renseignée, le garde-fou ne mesure plus la RAM de ce PC (sans rapport avec la VM) mais cette capacité, moins
    # les modèles déjà chargés sur la VM.
    ollama_remote_memory_gb: float | None = None
    # Réglages de vitesse d'un Ollama distant : une seule taille de contexte (sinon il recharge le modèle à chaque
    # étape) et le nombre de processeurs à utiliser (vide = choix d'Ollama).
    ollama_remote_ctx: int = 16_384
    ollama_num_thread: int | None = None
