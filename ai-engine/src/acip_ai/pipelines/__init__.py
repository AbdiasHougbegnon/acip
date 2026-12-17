"""Un pipeline par type de tâche. I0 : contrôle de bout en bout (llm.ping) et banc d'essai (benchmark.run)."""

from collections.abc import Callable

from ..contracts import LeasedTask
from ..llm import Outcome, TaskContext
from . import benchmark, ping

Pipeline = Callable[[LeasedTask, TaskContext], Outcome]

PIPELINES: dict[str, Pipeline] = {
    ping.TASK_TYPE: ping.run,
    benchmark.TASK_TYPE: benchmark.run,
}
