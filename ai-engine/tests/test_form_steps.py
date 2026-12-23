"""Candidature en plusieurs étapes (coordonnées, question, récapitulatif), dans un vrai Chrome sans affichage."""

from pathlib import Path

import pytest
from test_form_filler import FIXTURES, applicant, page  # noqa: F401  (fixture pytest)

from acip_ai.submit.form_filler import CONFIRMED, NOT_NEXT, Outcome, fill_and_submit


def run(page, tmp_path: Path, case: str) -> Outcome:  # noqa: F811
    return fill_and_submit(
        page,
        (FIXTURES / "apply_steps.html").as_uri() + f"?cas={case}",
        applicant(tmp_path),
        click_submit=True,
        accept_consent=True,
        shot=tmp_path / "shot.png",
    )


def test_every_step_is_crossed_and_the_application_is_sent_once(page, tmp_path) -> None:  # noqa: F811
    outcome = run(page, tmp_path, "complet")

    assert outcome.status == "SUBMITTED", outcome.reason
    assert "Votre candidature est envoyée" in outcome.confirmation
    assert {"firstName", "lastName", "email", "CV (PDF)", "letter"} <= set(outcome.filled)
    assert page.evaluate("window.envois") == 1, "une seule candidature"
    assert page.evaluate("window.cvPret") is True, "le dépôt du CV est terminé avant le clic"
    assert page.evaluate("window.alertes") == 0, "le formulaire d'alerte e-mail n'est jamais envoyé"


@pytest.mark.parametrize(
    ("case", "reason"),
    [
        ("question", "Êtes-vous disponible en mars"),
        ("bloque", "Adresse déjà utilisée"),
        ("email", "confirmer ton adresse e-mail"),
        ("motdepasse", "connexion"),
        ("inconnu", "non reconnue"),
    ],
)
def test_an_uncertain_step_gives_the_hand_back_and_is_never_declared_sent(
    page,  # noqa: F811
    tmp_path,
    case,
    reason,
) -> None:
    outcome = run(page, tmp_path, case)

    assert outcome.status == "NEEDS_USER"
    assert reason in outcome.reason
    assert page.evaluate("window.envois") == 0 and page.evaluate("window.alertes") == 0
    assert Path(outcome.screenshot).exists()


def test_confirmation_and_button_wording() -> None:
    for sent in (
        "Votre candidature a bien été envoyée",
        "Candidature envoyée !",
        "Votre candidature a été transmise",
    ):
        assert CONFIRMED.search(sent), sent
    for other in (
        "Une fois votre candidature envoyée",
        "Mes candidatures envoyées",
        "Envoyez votre candidature",
    ):
        assert not CONFIRMED.search(other), other
    assert NOT_NEXT.search("Continuer avec Google") and NOT_NEXT.search("Retour")
    assert not NOT_NEXT.search("Continuer ma candidature")
