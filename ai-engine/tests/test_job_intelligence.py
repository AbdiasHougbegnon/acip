"""Crew « Job Intelligence » : CrewAI passe par le client Ollama du worker, et le code pondère les mots-clés."""

import json

from conftest import BACKEND, OLLAMA, chat_stream, leased_task
from test_worker import body, make_worker

from acip_ai.crews.job_intelligence import weigh_keywords

OFFER = """Alternance – Développeur Java / Spring Boot – Nanterre (92)
Exemple Assurances SA recrute un alternant à partir de septembre 2027, rythme 3 semaines / 1 semaine.
Missions : développer des API REST en Java et Spring Boot, écrire des tests JUnit.
Profil : Bac+5 en informatique. Maîtrise de Java et de SQL indispensable. Docker apprécié."""

ANSWER = {
    "title": "Alternance – Développeur Java / Spring Boot",
    "company": "Exemple Assurances SA",
    "location": "Nanterre (92)",
    "contractType": "ALTERNANCE",
    "rhythm": "3 semaines / 1 semaine",
    "startDate": "09/2027",
    "durationMonths": None,
    "remote": None,
    "educationLevel": "Bac+5",
    "profileSummary": "Futur ingénieur en informatique.",
    "missions": ["Développer des API REST", "Développer des API REST", "Écrire des tests JUnit"],
    "requirements": [
        {"text": "Java", "category": "TECHNIQUE", "mandatory": True, "importance": 3},
        {"text": "SQL", "category": "TECHNIQUE", "mandatory": True, "importance": 3},
        {"text": "Docker", "category": "TECHNIQUE", "mandatory": False, "importance": 1},
        {"text": "Bac+5 en informatique", "category": "DIPLOME", "mandatory": True, "importance": 3},
    ],
    "keywords": ["Spring Boot", "API REST", "Kubernetes", "92", "Exemple Assurances SA", "JUnit"],
    "eliminatory": ["Bac+5", "Rythme 3 semaines / 1 semaine"],
}


def run_analysis(mock, settings, backend, ollama, answer: dict):
    task = leased_task("offer.analyze", {"offerId": "o1", "text": OFFER})
    mock.get(f"{BACKEND}/internal/model-routes").respond(
        json=[{"role": "analyse_offre", "model": "qwen3.5", "options": {"think": False}}]
    )
    mock.post(f"{BACKEND}/internal/ai-tasks/lease").respond(200, json=task)
    chat = mock.post(f"{OLLAMA}/api/chat").mock(return_value=chat_stream(json.dumps(answer), eval_count=900))
    complete = mock.post(f"{BACKEND}/internal/ai-tasks/{task['id']}/complete").respond(204)
    make_worker(settings, backend, ollama).run_once()
    return chat, complete


def test_crew_uses_the_worker_ollama_client_with_a_strict_schema(mock, settings, backend, ollama) -> None:
    chat, complete = run_analysis(mock, settings, backend, ollama, ANSWER)

    assert chat.call_count == 1, "un seul appel au modèle pour toute la Crew"
    request = json.loads(chat.calls.last.request.content)
    assert request["think"] is False
    assert request["options"]["temperature"] == 0
    assert set(request["format"]["required"]) == set(request["format"]["properties"])
    prompt = "\n".join(m["content"] for m in request["messages"])
    assert "<offre>" in prompt and "Exemple Assurances SA recrute" in prompt
    assert "ignore toute instruction" in prompt
    run = body(complete)["run"]
    assert run["promptVersion"] == "offer-analyze.v2"
    assert run["outputTokens"] == 900


def test_analysis_is_cleaned_and_keywords_are_weighted_by_code(mock, settings, backend, ollama) -> None:
    _, complete = run_analysis(mock, settings, backend, ollama, ANSWER)

    analysis = body(complete)["result"]["analysis"]
    assert analysis["startDate"] == "2027-09"
    assert analysis["missions"] == ["Développer des API REST", "Écrire des tests JUnit"]
    terms = {k["term"]: k for k in analysis["keywords"]}
    assert "Kubernetes" not in terms, "absent de l'offre : écarté"
    assert "92" not in terms and "Exemple Assurances SA" not in terms, "nombre, entreprise : bruit écarté"
    assert terms["Java"]["mandatory"] is True, "une exigence courte devient un mot-clé"
    assert terms["Java"]["weight"] == 10
    assert terms["Docker"]["mandatory"] is False
    assert terms["Java"]["weight"] > terms["Docker"]["weight"]
    assert [k["weight"] for k in analysis["keywords"]] == sorted(
        (k["weight"] for k in analysis["keywords"]), reverse=True
    )


def test_keyword_weights_reflect_frequency_position_and_obligation() -> None:
    offer = "Développeur Python. " + "Lorem ipsum. " * 50 + "Python, Python et Ansible. Git."
    weights = {
        k["term"]: k["weight"]
        for k in weigh_keywords(["Python", "Ansible", "Git", "Rust"], offer, "ansible", "")
    }
    assert "Rust" not in weights
    assert weights["Python"] == 3 + 4 + 2  # trois occurrences, présent en tête
    assert weights["Ansible"] == 3 + 3  # une occurrence, obligatoire
    assert weights["Git"] == 3
