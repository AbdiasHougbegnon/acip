"""Messages échangés avec le backend. Miroir de contracts/ai-task.v1.schema.json (vérifié par les tests)."""

from datetime import datetime
from typing import Any
from uuid import UUID

from pydantic import BaseModel, ConfigDict, Field
from pydantic.alias_generators import to_camel


class Contract(BaseModel):
    model_config = ConfigDict(alias_generator=to_camel, populate_by_name=True, extra="forbid")

    def to_json(self) -> dict[str, Any]:
        return self.model_dump(mode="json", by_alias=True)


class LeaseRequest(Contract):
    worker_id: str = Field(min_length=1, max_length=100)
    types: list[str] = Field(min_length=1)


class LeasedTask(Contract):
    id: UUID
    type: str
    payload: dict[str, Any]
    priority: int
    attempt: int = Field(ge=1)
    max_attempts: int = Field(ge=1)
    lease_token: UUID
    lease_expires_at: datetime


class RunMetadata(Contract):
    model: str | None = None
    model_digest: str | None = None
    prompt_version: str | None = None
    started_at: datetime
    duration_ms: int = Field(ge=0)
    prompt_tokens: int | None = Field(default=None, ge=0)
    output_tokens: int | None = Field(default=None, ge=0)


class CompleteRequest(Contract):
    lease_token: UUID
    result: dict[str, Any]
    run: RunMetadata


class FailRequest(Contract):
    lease_token: UUID
    error: str = Field(min_length=1, max_length=4000)
    retryable: bool
    run: RunMetadata | None = None


class ReleaseRequest(Contract):
    lease_token: UUID
    delay_seconds: int = Field(ge=0, le=3600)
    reason: str = Field(min_length=1, max_length=1000)


class ModelRoute(Contract):
    role: str
    model: str
    options: dict[str, Any] = Field(default_factory=dict)


class ModelInventoryItem(Contract):
    name: str
    digest: str
    size_bytes: int = Field(ge=0)
    parameter_size: str | None = None
    quantization: str | None = None
    family: str | None = None
    capabilities: list[str] = Field(default_factory=list)
    context_length: int | None = None
    loaded: bool = False


class ModelBenchmarkResult(Contract):
    model: str
    model_digest: str | None = None
    role: str
    prompt_version: str
    output_tokens_per_second: float | None = None
    prompt_tokens_per_second: float | None = None
    ttft_ms: int | None = None
    load_ms: int | None = None
    total_ms: int = Field(ge=0)
    json_valid: bool | None = None
    passed: bool
    notes: str | None = None
    machine: dict[str, Any] = Field(default_factory=dict)
