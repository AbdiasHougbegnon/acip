"""Critère R — Soumission assistée, de la tâche « application.submit » au formulaire reçu par le site.

Le payload est celui que le backend envoie après « Valider » (exemple partagé dans contracts/submit, dont le backend
vérifie la forme). La vraie tâche du worker tourne dans le vrai Chrome (sans affichage) sur des pages locales qui
reproduisent Greenhouse, Lever et SmartRecruiters, servies par un petit serveur qui reçoit réellement le formulaire :
on vérifie ce que le « site » a reçu, documents compris.

- Rien ne bloque : le formulaire est rempli, les documents sont joints, il est soumis une seule fois et la
  confirmation est lue.
- Un blocage (CAPTCHA, connexion, consentement non autorisé, envoi final non autorisé) : l'automate s'arrête avant
  « Soumettre » ; le site ne reçoit rien et une capture reste.
"""

import copy
import json
import shutil
import threading
from datetime import UTC, datetime, timedelta
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path
from uuid import uuid4

import pytest

from acip_ai.contracts import LeasedTask
from acip_ai.llm import TaskContext
from acip_ai.submit import pipeline

CONTRACTS = Path(__file__).resolve().parents[2] / "contracts"
EXAMPLE = json.loads((CONTRACTS / "submit" / "application-submit.payload.json").read_text(encoding="utf-8"))
CHROME = Path("C:/Program Files/Google/Chrome/Application/chrome.exe")
CV_BYTES = b"%PDF-1.4 CONTENU-DU-CV"
LETTER_BYTES = b"%PDF-1.4 CONTENU-DE-LA-LETTRE"
CONFIRMATION = "<p>Merci pour votre candidature, elle a bien été reçue.</p>"
RESULT_KEYS_READ_BY_THE_BACKEND = {"status", "reason", "filled", "confirmation", "screenshot"}

CAPTCHA_BOX = '<div class="g-recaptcha" style="width:304px;height:78px"></div>'
CONSENT_BOX = (
    '<label><input type="checkbox" name="rgpd" required> J\'accepte la politique de confidentialité</label>'
)


def _form(name: str, body: str, button: str, extra: str = "") -> str:
    return (
        f'<!doctype html><html lang="fr"><head><meta charset="utf-8"><title>{name}</title></head><body>'
        f'<h1>Alternance Administrateur systèmes</h1>'
        f'<form method="post" action="/submit/{name}" enctype="multipart/form-data">{body}{extra}'
        f'<button type="submit">{button}</button></form></body></html>'
    )


GREENHOUSE_FIELDS = (
    '<label for="a">First Name *</label><input id="a" name="first_name" required>'
    '<label for="b">Last Name *</label><input id="b" name="last_name" required>'
    '<label for="c">Email *</label><input id="c" name="email" required>'
    '<label for="d">Phone</label><input id="d" name="phone">'
    '<fieldset><legend>Resume/CV *</legend><input type="file" name="resume" required></fieldset>'
    '<fieldset><legend>Cover Letter</legend><input type="file" name="cover_letter"></fieldset>'
)

PAGES = {
    "greenhouse": _form("greenhouse", GREENHOUSE_FIELDS, "Submit Application"),
    "lever": _form(
        "lever",
        '<label>Resume/CV <input type="file" name="resume" required></label>'
        '<label>Full name <input name="name" required></label>'
        '<label>Email <input type="email" name="email" required></label>'
        '<label>Phone <input type="tel" name="phone"></label>',
        "Submit application",
    ),
    "smartrecruiters": (
        '<!doctype html><html lang="fr"><head><meta charset="utf-8"><title>smartrecruiters</title></head><body>'
        '<h1>Alternance Systèmes et réseaux</h1>'
        '<button type="button" onclick="document.getElementById(\'f\').hidden=false;this.hidden=true">Postuler</button>'
        '<form id="f" hidden method="post" action="/submit/smartrecruiters" enctype="multipart/form-data">'
        '<label for="a">Prénom *</label><input id="a" name="firstName" required>'
        '<label for="b">Nom de famille *</label><input id="b" name="lastName" required>'
        '<label for="c">Adresse e-mail *</label><input id="c" name="email" type="email" required>'
        '<label for="d">Numéro de téléphone</label><input id="d" name="phone" type="tel">'
        '<label for="e">CV *</label><input id="e" type="file" name="cv" required>'
        '<button type="submit">Envoyer ma candidature</button></form></body></html>'
    ),
    "captcha": _form("captcha", GREENHOUSE_FIELDS, "Submit Application", CAPTCHA_BOX),
    "consent": _form("consent", GREENHOUSE_FIELDS, "Submit Application", CONSENT_BOX),
    "login": _form(
        "login",
        '<label for="u">E-mail</label><input id="u" type="email" name="email">'
        '<label for="p">Mot de passe</label><input id="p" type="password" name="password">',
        "Se connecter",
    ),
}


class Site:
    """Petit « site de recrutement » local : sert les pages et enregistre ce que le formulaire reçoit."""

    def __init__(self) -> None:
        self.submits: list[tuple[str, str, bytes]] = []
        site = self

        class Handler(BaseHandler):
            owner = site

        self._server = ThreadingHTTPServer(("127.0.0.1", 0), Handler)
        self.base = f"http://127.0.0.1:{self._server.server_address[1]}"
        threading.Thread(target=self._server.serve_forever, daemon=True).start()

    def received(self, name: str) -> list[bytes]:
        return [body for n, _, body in self.submits if n == name]

    def close(self) -> None:
        self._server.shutdown()
        self._server.server_close()


class BaseHandler(BaseHTTPRequestHandler):
    owner: Site

    def log_message(self, *args) -> None:  # silence
        pass

    def _send(self, html: str, status: int = 200) -> None:
        data = html.encode("utf-8")
        self.send_response(status)
        self.send_header("Content-Type", "text/html; charset=utf-8")
        self.send_header("Content-Length", str(len(data)))
        self.end_headers()
        self.wfile.write(data)

    def do_GET(self) -> None:
        page = PAGES.get(self.path.strip("/"))
        self._send(page, 200) if page else self._send("<p>introuvable</p>", 404)

    def do_POST(self) -> None:
        length = int(self.headers.get("Content-Length", 0))
        body = self.rfile.read(length)
        name = self.path.rsplit("/", 1)[-1]
        self.owner.submits.append((name, self.headers.get("Content-Type", ""), body))
        self._send(f"<!doctype html><html><body>{CONFIRMATION}</body></html>")


@pytest.fixture
def site():
    s = Site()
    yield s
    s.close()


@pytest.fixture
def run_task(site, tmp_path, monkeypatch):
    if not CHROME.exists() and not shutil.which("chrome"):
        pytest.skip("Chrome absent")
    monkeypatch.setattr(pipeline, "WORK_DIR", tmp_path / "submissions")

    def run(page: str, **overrides) -> dict:
        payload = copy.deepcopy(EXAMPLE)
        payload.update(
            applicationId=str(uuid4()),
            url=f"{site.base}/{page}",
            headless=True,
            profileDir=str(tmp_path / f"profile-{page}"),
        )
        payload.update(overrides)
        task = LeasedTask(
            id=uuid4(),
            type=pipeline.TASK_TYPE,
            payload=payload,
            priority=9,
            attempt=1,
            max_attempts=5,
            lease_token=uuid4(),
            lease_expires_at=datetime.now(UTC) + timedelta(minutes=10),
        )
        files = {payload["files"]["cv"]: CV_BYTES, payload["files"]["letter"]: LETTER_BYTES}
        ctx = TaskContext(ollama=None, guard=None, routes={}, download=lambda path: files[path])
        return pipeline.run(task, ctx).result

    return run


@pytest.mark.parametrize("page", ["greenhouse", "lever", "smartrecruiters"])
def test_acceptanceR_after_validation_the_form_is_filled_documents_attached_and_submitted_once(
    page, run_task, site
) -> None:
    result = run_task(page)

    assert result["status"] == "SUBMITTED", result["reason"]
    assert "Merci pour votre candidature" in result["confirmation"]
    assert set(result) <= RESULT_KEYS_READ_BY_THE_BACKEND
    assert Path(result["screenshot"]).exists()
    received = site.received(page)
    assert len(received) == 1, "une seule soumission"
    body = received[0]
    assert b"alex@example.org" in body and "Démo".encode() in body, "formulaire rempli"
    assert CV_BYTES in body, "CV joint"
    if page == "greenhouse":
        assert LETTER_BYTES in body, "lettre de motivation jointe"


@pytest.mark.parametrize(
    ("page", "overrides", "reason"),
    [
        ("captcha", {}, "CAPTCHA"),
        ("login", {}, "connexion"),
        ("consent", {"acceptConsent": False}, "consentement"),
        ("greenhouse", {"clickSubmit": False}, "réservé à toi"),
    ],
)
def test_acceptanceR_a_blocker_stops_the_automation_before_submitting(
    page, overrides, reason, run_task, site
) -> None:
    result = run_task(page, **overrides)

    assert result["status"] == "NEEDS_USER"
    assert reason in result["reason"]
    assert site.received(page) == [], "le site ne reçoit rien"
    assert set(result) <= RESULT_KEYS_READ_BY_THE_BACKEND
    assert Path(result["screenshot"]).exists(), "une capture montre ce que l'automate voyait"


def test_the_window_is_kept_open_for_the_user_only_when_asked_and_stops_when_closed() -> None:
    class FakePage:
        def __init__(self) -> None:
            self.closed, self.ticks = False, 0

        def is_closed(self) -> bool:
            return self.closed

        def wait_for_timeout(self, ms: int) -> None:
            self.ticks += 1
            if self.ticks == 3:
                self.closed = True  # l'utilisateur ferme la fenêtre après 3 s

    class FakeContext:
        def __init__(self, page) -> None:
            self.pages = [page]

    page = FakePage()
    pipeline.keep_open(FakeContext(page), 120)
    assert page.ticks == 3, "l'attente s'arrête dès que la fenêtre est fermée"

    still_open = FakePage()
    still_open.ticks = -1_000  # ne se ferme pas dans le temps imparti
    pipeline.keep_open(FakeContext(still_open), 5)
    assert still_open.ticks == -1_000 + 5, "l'attente s'arrête après le délai"

    never = FakePage()
    pipeline.keep_open(FakeContext(never), 0)
    assert never.ticks == 0, "0 seconde : fermeture immédiate"


def test_acceptanceR_consent_is_ticked_only_when_the_user_allowed_it(run_task, site) -> None:
    result = run_task("consent", acceptConsent=True)

    assert result["status"] == "SUBMITTED", result["reason"]
    assert "consentement" in result["filled"]
    assert len(site.received("consent")) == 1
