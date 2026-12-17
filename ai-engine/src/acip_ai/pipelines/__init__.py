"""Un pipeline par type de tâche : contrôle (llm.ping), banc d'essai (benchmark.run), extraction du profil."""

from collections.abc import Callable

from ..contracts import LeasedTask
from ..crews import job_intelligence
from ..llm import Outcome, TaskContext
from . import benchmark, match, ping, profile_extract

Pipeline = Callable[[LeasedTask, TaskContext], Outcome]

PIPELINES: dict[str, Pipeline] = {
    ping.TASK_TYPE: ping.run,
    benchmark.TASK_TYPE: benchmark.run,
    profile_extract.TASK_TYPE: profile_extract.run,
    job_intelligence.TASK_TYPE: job_intelligence.run,
    match.TASK_TYPE: match.run,
}
