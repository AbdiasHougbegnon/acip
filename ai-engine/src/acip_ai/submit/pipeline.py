"""Tâche application.submit : ouvre l'offre dans Chrome, remplit le formulaire, envoie si rien ne bloque.

Les documents sont ceux figés à l'approbation, téléchargés depuis le backend. Aucun modèle n'intervient : les
coordonnées ne quittent pas le portable, sauf vers le site de l'employeur, ce qui est l'objet même de l'envoi.
"""

import contextlib
from datetime import UTC, datetime

from ..config import REPO_ROOT
from ..contracts import LeasedTask
from ..llm import Outcome, PipelineError, TaskContext, run_metadata
from .form_filler import Applicant, fill_and_submit

TASK_TYPE = "application.submit"
PROMPT_VERSION = "submit.v1"
PROFILE_DIR = REPO_ROOT / "data" / "chrome-profile"
WORK_DIR = REPO_ROOT / "data" / "submissions"


def run(task: LeasedTask, ctx: TaskContext) -> Outcome:
    started = datetime.now(UTC)
    p = task.payload
    app_id, url = str(p.get("applicationId") or ""), str(p.get("url") or "")
    if not app_id or not url.startswith(("http://", "https://")):
        raise PipelineError("Candidature ou adresse de l'offre manquante", retryable=False)
    folder = WORK_DIR / app_id
    folder.mkdir(parents=True, exist_ok=True)
    cv = folder / "CV.pdf"
    cv.write_bytes(ctx.download(p["files"]["cv"]))
    letter = None
    if p["files"].get("letter"):
        letter = folder / "Lettre_de_motivation.pdf"
        letter.write_bytes(ctx.download(p["files"]["letter"]))
    applicant = Applicant(
        values={k: str(v) for k, v in (p.get("values") or {}).items() if v}, cv_pdf=cv, letter_pdf=letter
    )

    from playwright.sync_api import sync_playwright

    with sync_playwright() as pw:
        context = pw.chromium.launch_persistent_context(
            str(p.get("profileDir") or PROFILE_DIR),
            channel=str(p.get("channel") or "chrome"),
            headless=bool(p.get("headless", False)),
            accept_downloads=False,
        )
        try:
            page = context.pages[0] if context.pages else context.new_page()
            outcome = fill_and_submit(
                page,
                url,
                applicant,
                click_submit=bool(p.get("clickSubmit", True)),
                accept_consent=bool(p.get("acceptConsent", False)),
                allow_restricted=bool(p.get("allowRestricted", False)),
                shot=folder / "capture.png",
            )
        except Exception as exc:
            shot = folder / "capture.png"
            with contextlib.suppress(Exception):
                page.screenshot(path=str(shot), full_page=True)
            return Outcome(
                result={
                    "status": "NEEDS_USER",
                    "reason": f"Erreur dans la page : {str(exc)[:300]}",
                    "filled": [],
                    "screenshot": str(shot) if shot.exists() else None,
                },
                run=run_metadata(started, None, PROMPT_VERSION, "chrome"),
            )
        finally:
            context.close()
    return Outcome(
        result={
            "status": outcome.status,
            "reason": outcome.reason,
            "filled": outcome.filled,
            "confirmation": outcome.confirmation,
            "screenshot": outcome.screenshot,
        },
        run=run_metadata(started, None, PROMPT_VERSION, "chrome"),
    )
