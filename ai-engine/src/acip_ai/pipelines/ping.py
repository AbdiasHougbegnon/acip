"""llm.ping : vérifie la chaîne complète backend → worker → Ollama → backend sur un rôle donné."""

from datetime import UTC, datetime

from pydantic import BaseModel

from ..contracts import LeasedTask
from ..llm import Outcome, TaskContext, generate_structured, run_metadata

TASK_TYPE = "llm.ping"
PROMPT_VERSION = "ping.v1"


class PingAnswer(BaseModel):
    answer: str


def run(task: LeasedTask, ctx: TaskContext) -> Outcome:
    started = datetime.now(UTC)
    role = str(task.payload.get("role", "extraction"))
    route = ctx.route(role)
    answer, chat = generate_structured(
        ctx,
        route,
        [{"role": "user", "content": 'Réponds avec le JSON {"answer": "READY"} et rien d\'autre.'}],
        PingAnswer,
        extra_options={"num_predict": 32},
    )
    return Outcome(
        result={"answer": answer.answer, "role": role, "model": route.model},
        run=run_metadata(started, chat, PROMPT_VERSION, route.model),
    )
