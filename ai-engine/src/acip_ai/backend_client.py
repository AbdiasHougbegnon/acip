"""Client de l'API interne du backend. Le worker n'a aucun autre accès aux données."""

from uuid import UUID

import httpx

from .contracts import (
    CompleteRequest,
    FailRequest,
    LeasedTask,
    LeaseRequest,
    ModelBenchmarkResult,
    ModelInventoryItem,
    ModelRoute,
    ReleaseRequest,
    RunMetadata,
)

TOKEN_HEADER = "X-Acip-Worker-Token"


class LeaseLost(RuntimeError):
    """Le backend refuse le bail (409) : la tâche a été reprise ailleurs, le résultat doit être abandonné."""


class BackendUnavailable(RuntimeError):
    """Le backend ne répond pas."""


class BackendClient:
    def __init__(self, base_url: str, token: str, client: httpx.Client | None = None) -> None:
        self._http = client or httpx.Client(
            base_url=base_url, timeout=httpx.Timeout(10.0), headers={TOKEN_HEADER: token}
        )

    def close(self) -> None:
        self._http.close()

    def _post(self, path: str, body: object) -> httpx.Response:
        try:
            response = self._http.post(path, json=body)
        except httpx.TransportError as exc:
            raise BackendUnavailable(str(exc)) from exc
        if response.status_code == 409:
            raise LeaseLost(response.text)
        response.raise_for_status()
        return response

    def lease(self, worker_id: str, types: list[str]) -> LeasedTask | None:
        response = self._post(
            "/internal/ai-tasks/lease", LeaseRequest(worker_id=worker_id, types=types).to_json()
        )
        if response.status_code == 204:
            return None
        return LeasedTask.model_validate(response.json())

    def heartbeat(self, task_id: UUID, lease_token: UUID) -> None:
        self._post(f"/internal/ai-tasks/{task_id}/heartbeat", {"leaseToken": str(lease_token)})

    def complete(self, task_id: UUID, lease_token: UUID, result: dict, run: RunMetadata) -> None:
        body = CompleteRequest(lease_token=lease_token, result=result, run=run).to_json()
        self._post(f"/internal/ai-tasks/{task_id}/complete", body)

    def fail(
        self, task_id: UUID, lease_token: UUID, error: str, retryable: bool, run: RunMetadata | None = None
    ) -> str:
        body = FailRequest(
            lease_token=lease_token, error=error[:4000], retryable=retryable, run=run
        ).to_json()
        return self._post(f"/internal/ai-tasks/{task_id}/fail", body).json()["status"]

    def release(self, task_id: UUID, lease_token: UUID, delay_seconds: int, reason: str) -> None:
        body = ReleaseRequest(
            lease_token=lease_token, delay_seconds=delay_seconds, reason=reason[:1000]
        ).to_json()
        self._post(f"/internal/ai-tasks/{task_id}/release", body)

    def download(self, path: str) -> bytes:
        """Fichier interne (documents figés d'une candidature), avec le jeton du worker."""
        try:
            response = self._http.get(path, timeout=60.0)
        except httpx.TransportError as exc:
            raise BackendUnavailable(str(exc)) from exc
        response.raise_for_status()
        return response.content

    def model_routes(self) -> list[ModelRoute]:
        try:
            response = self._http.get("/internal/model-routes")
        except httpx.TransportError as exc:
            raise BackendUnavailable(str(exc)) from exc
        response.raise_for_status()
        return [ModelRoute.model_validate(r) for r in response.json()]

    def report_inventory(self, items: list[ModelInventoryItem]) -> None:
        try:
            response = self._http.put("/internal/models/inventory", json=[i.to_json() for i in items])
        except httpx.TransportError as exc:
            raise BackendUnavailable(str(exc)) from exc
        response.raise_for_status()

    def report_benchmarks(self, results: list[ModelBenchmarkResult]) -> None:
        self._post("/internal/model-benchmarks", [r.to_json() for r in results])
