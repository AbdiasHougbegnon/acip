"""Un pipeline par type de tâche : contrôle (llm.ping), banc d'essai (benchmark.run), extraction du profil."""

from collections.abc import Callable

from ..contracts import LeasedTask
from ..crews import cv_generation, job_intelligence
from ..llm import Outcome, TaskContext
from ..submit import offer_fetch
from ..submit import pipeline as submit
from . import ats, benchmark, match, ping, profile_extract

Pipeline = Callable[[LeasedTask, TaskContext], Outcome]

PIPELINES: dict[str, Pipeline] = {
    ping.TASK_TYPE: ping.run,
    benchmark.TASK_TYPE: benchmark.run,
    profile_extract.TASK_TYPE: profile_extract.run,
    job_intelligence.TASK_TYPE: job_intelligence.run,
    match.TASK_TYPE: match.run,
    cv_generation.TASK_TYPE: cv_generation.run,
    cv_generation.OPTIMIZE_TASK_TYPE: cv_generation.run_optimize,
    ats.TASK_TYPE: ats.run,
    submit.TASK_TYPE: submit.run,
    offer_fetch.TASK_TYPE: offer_fetch.run,
}
