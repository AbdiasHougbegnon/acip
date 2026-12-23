"""Tâche offer.fetch : lit une annonce dans le Chrome d'ACIP (fenêtre visible, connexions de l'utilisateur).

Sert aux sites qui refusent les lectures sans navigateur (Indeed, LinkedIn, Glassdoor, une fois autorisés par
l'utilisateur). Aucun modèle n'intervient. Si une vérification anti-robot ou une page de connexion apparaît, la
fenêtre reste ouverte et attend que l'utilisateur la valide lui-même : elle n'est jamais contournée. Le HTML est
renvoyé au backend, qui en extrait le texte de l'annonce.
"""

import re
from datetime import UTC, datetime
from typing import Any

from ..config import REPO_ROOT
from ..contracts import LeasedTask
from ..llm import Outcome, PipelineError, TaskContext, run_metadata
from .form_filler import _blocked

TASK_TYPE = "offer.fetch"
PROMPT_VERSION = "offer-fetch.v1"
PROFILE_DIR = REPO_ROOT / "data" / "chrome-profile"
WORK_DIR = REPO_ROOT / "data" / "submissions" / "offer-fetch"
MAX_HTML_CHARS = 3_000_000
INTERSTITIAL_TITLE = re.compile(
    r"^\s*(un instant|just a moment|vérification|verify|security check|attention required)", re.I
)


# Pages de connexion des sites concernés (adresse) : l'annonce n'est pas lisible tant que l'utilisateur n'est pas connecté.
LOGIN_URL = re.compile(
    r"(accounts|secure|auth)\.indeed\.[a-z.]+|indeed\.[a-z.]+/(account/)?(login|signin)|linkedin\.com/(login|uas/|authwall|checkpoint)"
    r"|glassdoor\.[a-z.]+/(profile/)?(login|member/auth)|/signin\b|/sign-in\b|/login\b",
    re.I,
)
LOGIN_TITLE = re.compile(r"^\s*(sign in|se connecter|connexion|log in|login)\b", re.I)


def _waiting_reason(page: Any) -> str | None:
    if reason := _blocked(page):
        return reason
    if INTERSTITIAL_TITLE.search(page.title() or ""):
        return "Vérification du site (« un instant… ») : à valider dans la fenêtre Chrome d'ACIP."
    if LOGIN_URL.search(page.url or "") or LOGIN_TITLE.search(page.title() or ""):
        return "Page de connexion : connecte-toi dans la fenêtre Chrome d'ACIP (elle garde ta connexion ensuite)."
    return None


def fetch_page(page: Any, url: str, *, wait_seconds: int) -> dict[str, Any]:
    """Ouvre l'adresse et attend, au plus wait_seconds, que l'utilisateur ait validé une vérification ou se soit connecté."""
    page.goto(url, wait_until="domcontentloaded", timeout=45_000)
    page.wait_for_timeout(2_000)
    waited, reason, was_waiting = 0, None, False
    while (reason := _waiting_reason(page)) and waited < wait_seconds:
        was_waiting = True
        page.wait_for_timeout(2_000)
        waited += 2
    if reason:
        return {"status": "BLOCKED", "reason": reason, "finalUrl": page.url}
    if was_waiting:
        # Après la connexion le site renvoie souvent à l'accueil : on rouvre l'annonce demandée.
        page.goto(url, wait_until="domcontentloaded", timeout=45_000)
        page.wait_for_timeout(2_000)
        if reason := _waiting_reason(page):
            return {"status": "BLOCKED", "reason": reason, "finalUrl": page.url}
    page.wait_for_timeout(1_500)
    return {"status": "OK", "html": page.content()[:MAX_HTML_CHARS], "finalUrl": page.url}


def run(task: LeasedTask, ctx: TaskContext) -> Outcome:
    started = datetime.now(UTC)
    p = task.payload
    url = str(p.get("url") or "")
    if not url.startswith(("http://", "https://")):
        raise PipelineError("Adresse de l'offre manquante ou invalide", retryable=False)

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
            try:
                result = fetch_page(page, url, wait_seconds=int(p.get("waitSeconds", 120)))
            except Exception as exc:
                result = {
                    "status": "FAILED",
                    "reason": f"Erreur dans la page : {str(exc)[:300]}",
                    "finalUrl": page.url,
                }
            if result["status"] != "OK":
                WORK_DIR.mkdir(parents=True, exist_ok=True)
                shot = WORK_DIR / "capture.png"
                try:
                    page.screenshot(path=str(shot), full_page=True)
                    result["screenshot"] = str(shot)
                except Exception:
                    pass
        finally:
            context.close()
    return Outcome(result=result, run=run_metadata(started, None, PROMPT_VERSION, "chrome"))
