"""Masquage de l'identité : rien de personnel n'atteint le modèle, tout est remis par le code."""

import json

from conftest import BACKEND, OLLAMA, chat_stream, leased_task
from test_worker import body, make_worker

from acip_ai.privacy import mask, restore

CV = """Abdou Exemple
12 bis rue de l'Exemple, 75011 Paris
abdou.exemple@example.org | 06 12 34 56 78 | +229 97 12 34 56
linkedin.com/in/abdou-exemple · https://github.com/abdou-exemple · https://abdou.dev
Stage chez Démo SAS (2024-09 2026-06), 3 cours suivis en ligne.
Contact : ABDOU EXEMPLE."""


def test_contact_details_links_address_and_known_name_are_masked() -> None:
    masked = mask(CV, ["Abdou", "Exemple"])
    for secret in (
        "abdou.exemple@example.org",
        "06 12 34 56 78",
        "+229 97 12 34 56",
        "linkedin.com/in/abdou-exemple",
        "github.com/abdou-exemple",
        "abdou.dev",
        "12 bis rue de l'Exemple",
        "Abdou",
        "ABDOU",
    ):
        assert secret not in masked.text, secret
    assert "75011 Paris" in masked.text, "ville et code postal restent : ils servent à comparer les lieux"
    assert "(2024-09 2026-06)" in masked.text, "une plage de dates n'est pas un numéro"
    assert "Démo SAS" in masked.text and "3 cours suivis" in masked.text
    assert masked.of_kind("EMAIL") == ["abdou.exemple@example.org"]
    assert masked.of_kind("TELEPHONE") == ["06 12 34 56 78", "+229 97 12 34 56"]


def test_restore_puts_every_value_back() -> None:
    masked = mask(CV, ["Abdou", "Exemple"])
    assert restore(masked.text, masked).replace("ABDOU EXEMPLE", "Abdou Exemple") == CV.replace(
        "ABDOU EXEMPLE", "Abdou Exemple"
    )
    assert restore({"a": ["[EMAIL_1]", {"b": "[PRENOM] [NOM]"}]}, masked) == {
        "a": ["abdou.exemple@example.org", {"b": "Abdou Exemple"}]
    }


def test_profile_extraction_never_sends_identity_and_still_returns_it(
    mock, settings, backend, ollama
) -> None:
    task = leased_task(
        "profile.extract", {"documentId": "d1", "text": CV, "knownNames": ["Abdou", "Exemple"]}
    )
    mock.post(f"{BACKEND}/internal/ai-tasks/lease").respond(200, json=task)
    answer = {
        "identity": {
            "firstName": "[PRENOM]",
            "lastName": "[NOM]",
            "email": "[EMAIL_1]",
            "phone": None,
            "linkedin": "[LIEN_1]",
            "github": "[LIEN_9]",
        },
        "experiences": [{"company": "Démo SAS", "title": "Stagiaire"}],
    }
    chat = mock.post(f"{OLLAMA}/api/chat").mock(return_value=chat_stream(json.dumps(answer)))
    complete = mock.post(f"{BACKEND}/internal/ai-tasks/{task['id']}/complete").respond(204)

    make_worker(settings, backend, ollama).run_once()

    prompt = json.dumps(json.loads(chat.calls.last.request.content)["messages"], ensure_ascii=False)
    for secret in (
        "abdou.exemple@example.org",
        "06 12 34 56 78",
        "github.com/abdou-exemple",
        "rue de l'Exemple",
        "Abdou",
    ):
        assert secret not in prompt, secret
    identity = body(complete)["result"]["profile"]["identity"]
    assert identity["firstName"] == "Abdou" and identity["lastName"] == "Exemple"
    assert identity["email"] == "abdou.exemple@example.org"
    assert identity["phone"] == "06 12 34 56 78", "repris des valeurs masquées quand le modèle l'omet"
    assert identity["linkedin"] == "linkedin.com/in/abdou-exemple"
    assert identity["github"] == "https://github.com/abdou-exemple", (
        "marqueur inconnu ([LIEN_9]) remplacé par la vraie valeur"
    )
    assert identity["address"] == "12 bis rue de l'Exemple"
