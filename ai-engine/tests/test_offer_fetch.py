"""Lecture d'une annonce dans Chrome : page directe, vérification validée par l'utilisateur, vérification qui reste."""

import shutil
from pathlib import Path

import pytest

from acip_ai.submit.offer_fetch import fetch_page

FIXTURES = Path(__file__).parent / "fixtures"
CHROME = Path("C:/Program Files/Google/Chrome/Application/chrome.exe")


@pytest.fixture
def page():
    if not CHROME.exists() and not shutil.which("chrome"):
        pytest.skip("Chrome absent")
    from playwright.sync_api import sync_playwright

    with sync_playwright() as pw:
        browser = pw.chromium.launch(channel="chrome", headless=True)
        yield browser.new_page()
        browser.close()


def test_a_plain_offer_page_is_returned_as_html(page) -> None:
    result = fetch_page(page, (FIXTURES / "apply_form.html").as_uri(), wait_seconds=5)
    assert result["status"] == "OK"
    assert "Administrateur systèmes en alternance" in result["html"]


def test_the_page_waits_for_the_user_to_validate_a_check_then_returns_the_offer(page) -> None:
    result = fetch_page(page, (FIXTURES / "offer_after_check.html").as_uri(), wait_seconds=20)
    assert result["status"] == "OK"
    assert "superviser le parc" in result["html"]


def test_a_sign_in_wall_is_never_returned_as_the_offer(page) -> None:
    """Indeed redirige vers « Sign In » sans champ mot de passe : ce n'est pas l'annonce."""
    result = fetch_page(page, (FIXTURES / "offer_login_wall.html").as_uri(), wait_seconds=2)
    assert result["status"] == "BLOCKED"
    assert "connecte-toi" in result["reason"] and "html" not in result


def test_invisible_anti_bot_code_is_not_reported_as_a_captcha(page) -> None:
    """Indeed : page de connexion avec du code anti-robot invisible. Le message doit dire « connexion », pas « CAPTCHA »."""
    result = fetch_page(page, (FIXTURES / "offer_login_invisible_captcha.html").as_uri(), wait_seconds=2)
    assert result["status"] == "BLOCKED"
    assert "connecte-toi" in result["reason"] and "CAPTCHA" not in result["reason"]


def test_a_check_that_stays_is_reported_and_never_bypassed(page) -> None:
    result = fetch_page(page, (FIXTURES / "apply_captcha.html").as_uri(), wait_seconds=2)
    assert result["status"] == "BLOCKED"
    assert "CAPTCHA" in result["reason"] and "html" not in result
