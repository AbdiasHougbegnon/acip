"""Remplissage réel dans Chrome (sans affichage) sur des pages locales : formulaire simple, puis CAPTCHA."""

import shutil
from pathlib import Path

import pytest

from acip_ai.submit.form_filler import Applicant, fill_and_submit, match_field

FIXTURES = Path(__file__).parent / "fixtures"
CHROME = Path("C:/Program Files/Google/Chrome/Application/chrome.exe")


def test_field_labels_map_to_profile_values() -> None:
    assert match_field("Prénom *") == "firstName"
    assert match_field("Nom de famille") == "lastName"
    assert match_field("Adresse e-mail") == "email"
    assert match_field("Votre message au recruteur") == "letter"
    assert match_field("Couleur préférée") is None


@pytest.fixture
def page(tmp_path):
    if not CHROME.exists() and not shutil.which("chrome"):
        pytest.skip("Chrome absent")
    from playwright.sync_api import sync_playwright

    with sync_playwright() as pw:
        browser = pw.chromium.launch(channel="chrome", headless=True)
        yield browser.new_page()
        browser.close()


def applicant(tmp_path: Path) -> Applicant:
    cv = tmp_path / "CV.pdf"
    cv.write_bytes(b"%PDF-1.4 test")
    letter = tmp_path / "LM.pdf"
    letter.write_bytes(b"%PDF-1.4 test")
    return Applicant(
        values={
            "firstName": "Alex",
            "lastName": "Démo",
            "email": "alex@example.org",
            "phone": "0600000000",
            "letter": "Bonjour",
        },
        cv_pdf=cv,
        letter_pdf=letter,
    )


def test_a_simple_form_is_filled_submitted_and_confirmed(page, tmp_path) -> None:
    outcome = fill_and_submit(
        page,
        (FIXTURES / "apply_form.html").as_uri(),
        applicant(tmp_path),
        click_submit=True,
        accept_consent=False,
        shot=tmp_path / "shot.png",
    )
    assert outcome.status == "SUBMITTED", outcome.reason
    assert {"firstName", "lastName", "email", "phone", "CV (PDF)", "lettre (PDF)", "letter"} <= set(
        outcome.filled
    )
    assert "bien été reçue" in outcome.confirmation


def test_without_permission_to_click_the_form_is_only_filled(page, tmp_path) -> None:
    outcome = fill_and_submit(
        page,
        (FIXTURES / "apply_form.html").as_uri(),
        applicant(tmp_path),
        click_submit=False,
        accept_consent=False,
        shot=tmp_path / "shot.png",
    )
    assert outcome.status == "NEEDS_USER" and "réservé à toi" in outcome.reason


def test_a_captcha_always_stops_the_automation(page, tmp_path) -> None:
    outcome = fill_and_submit(
        page,
        (FIXTURES / "apply_captcha.html").as_uri(),
        applicant(tmp_path),
        click_submit=True,
        accept_consent=True,
        shot=tmp_path / "shot.png",
    )
    assert outcome.status == "NEEDS_USER" and "CAPTCHA" in outcome.reason


def test_linkedin_and_indeed_are_never_automated(tmp_path) -> None:
    class NoPage:
        def goto(self, *args, **kwargs):
            raise AssertionError("la page ne doit pas être ouverte")

    for url in ("https://www.linkedin.com/jobs/view/1/", "https://fr.indeed.com/viewjob?jk=1"):
        outcome = fill_and_submit(
            NoPage(),
            url,
            applicant(tmp_path),
            click_submit=True,
            accept_consent=True,
            shot=tmp_path / "s.png",
        )
        assert outcome.status == "NEEDS_USER" and "postule toi-même" in outcome.reason
