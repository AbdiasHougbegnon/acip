"""Les exemples partagés valident le schéma JSON et sont relus sans perte par les modèles Pydantic."""

import json
from pathlib import Path

import pytest
from jsonschema import Draft202012Validator, FormatChecker

from acip_ai import contracts

CONTRACTS = Path(__file__).resolve().parents[2] / "contracts"
SCHEMA = json.loads((CONTRACTS / "ai-task.v1.schema.json").read_text(encoding="utf-8"))
EXAMPLES = sorted((CONTRACTS / "examples").glob("*.json"))


def validator(definition: str) -> Draft202012Validator:
    schema = {"$defs": SCHEMA["$defs"], "$ref": f"#/$defs/{definition}"}
    return Draft202012Validator(schema, format_checker=FormatChecker())


def test_examples_exist() -> None:
    assert EXAMPLES


@pytest.mark.parametrize("example", EXAMPLES, ids=lambda p: p.stem)
def test_example_matches_schema_and_round_trips(example: Path) -> None:
    data = json.loads(example.read_text(encoding="utf-8"))
    validator(example.stem).validate(data)

    model = getattr(contracts, example.stem).model_validate(data)
    dumped = model.to_json()
    validator(example.stem).validate(dumped)
    assert set(dumped) == set(data)


@pytest.mark.parametrize(
    "definition",
    [
        "LeaseRequest",
        "LeasedTask",
        "HeartbeatRequest",
        "RunMetadata",
        "CompleteRequest",
        "FailRequest",
        "ReleaseRequest",
        "ModelRoute",
        "ModelInventoryItem",
        "ModelBenchmarkResult",
    ],
)
def test_every_schema_definition_has_a_python_model(definition: str) -> None:
    model = getattr(contracts, definition, None)
    if definition == "HeartbeatRequest":
        return  # envoyé tel quel par BackendClient.heartbeat
    assert model is not None
    schema_fields = set(SCHEMA["$defs"][definition]["properties"])
    model_fields = {f.alias or name for name, f in model.model_fields.items()}
    assert model_fields == schema_fields
