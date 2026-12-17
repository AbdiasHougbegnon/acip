"""Génération du CV : deux appels (plan puis rédaction), faits verrouillés insérés par le code, ajouts signalés."""

import json

from conftest import BACKEND, OLLAMA, chat_stream, leased_task
from test_match import ANALYSIS, PROFILE
from test_worker import body, make_worker

from acip_ai.crews.cv_generation import CvText, TargetPlan, assemble

FULL_PROFILE = {
    **PROFILE,
    "identity": {"firstName": "Alex", "lastName": "Démo", "email": "alex@example.org", "phone": "0600000000"},
    "experiences": [
        {**PROFILE["experiences"][0], "startDate": "2025-02", "endDate": "2025-07", "contractType": "STAGE"}
    ],
    "projects": [
        {"id": "p1", "name": "Assistant de révision", "description": "Quiz générés par un LLM local."}
    ],
    "certifications": [{"id": "c1", "name": "Démo Cloud Fondamentaux", "date": "2026-03"}],
}

PLAN = {
    "headline": "Développeur Java en alternance",
    "angle": "API REST et tests automatisés.",
    "experienceIds": ["x1", "inventé"],
    "projectIds": ["p1"],
    "skillsToHighlight": ["Java"],
    "skillsToAdd": ["Kubernetes"],
}

TEXT = {
    "title": "Développeur Java / Spring Boot en alternance",
    "summary": "Étudiant en cycle ingénieur, j'ai développé des API REST en Java et Spring Boot.",
    "experiences": [
        {
            "id": "x1",
            "title": "Développeur back-end",
            "bullets": [
                "• Développement d'API REST en Java et Spring Boot",
                "Déploiement des services sur Kubernetes",
                "Titulaire d'un Bac+8 en informatique",
                "Certifié Kubernetes Administrator en 2019",
            ],
        },
        {"id": "inexistant", "title": "Poste inventé", "bullets": ["Ne doit pas apparaître"]},
    ],
    "projects": [{"id": "p1", "bullets": ["Application de quiz avec un LLM local"]}],
    "skillGroups": [
        {
            "category": "Développement",
            "items": ["Java", "Spring Boot", "Kubernetes", "java", "Bac +2", "Alternance"],
        }
    ],
}


def test_locked_facts_come_from_the_profile_and_additions_are_flagged() -> None:
    cv = assemble(FULL_PROFILE, ANALYSIS, TargetPlan.model_validate(PLAN), CvText.model_validate(TEXT))

    assert cv["header"]["lastName"] == "Démo", "l'en-tête vient du profil"
    exp = cv["experiences"][0]
    assert (exp["company"], exp["startDate"], exp["endDate"]) == ("Démo SAS", "2025-02", "2025-07")
    assert exp["title"] == "Développeur back-end", "l'intitulé est libre"
    assert len(cv["experiences"]) == 1, "une expérience inconnue du profil est écartée"
    assert exp["bullets"][0] == "Développement d'API REST en Java et Spring Boot", "puces nettoyées"
    assert (
        cv["education"][0]["degreeLevel"] == "Bac+5"
        and cv["certifications"][0]["name"] == "Démo Cloud Fondamentaux"
    )
    assert cv["skills"] == [{"category": "Développement", "items": ["Java", "Spring Boot", "Kubernetes"]}]

    added = {(a["kind"], a["text"]) for a in cv["added"]}
    assert ("COMPETENCE", "Kubernetes") in added
    assert ("MISSION", "Déploiement des services sur Kubernetes") in added
    assert not any(a["text"] == "Java" for a in cv["added"]), "une compétence du profil n'est pas un ajout"


def test_fact_checks_block_invented_diplomas_and_certifications() -> None:
    cv = assemble(FULL_PROFILE, ANALYSIS, TargetPlan.model_validate(PLAN), CvText.model_validate(TEXT))
    messages = [(c["level"], c["message"]) for c in cv["checks"]]
    assert any(level == "BLOQUANT" and "Bac+8" in m for level, m in messages)
    assert any(level == "BLOQUANT" and "Certification" in m for level, m in messages)
    assert any(level == "ATTENTION" and "2019" in m for level, m in messages)
    assert "Kubernetes" in cv["keywords"]["covered"]


def test_pipeline_plans_then_writes_without_sending_identity(mock, settings, backend, ollama) -> None:
    task = leased_task(
        "cv.generate",
        {
            "offerId": "o1",
            "profile": FULL_PROFILE,
            "analysis": ANALYSIS,
            "match": {"toAdd": ["Terraform"], "summary": {"strengths": [], "missingKeywords": []}},
        },
    )
    mock.get(f"{BACKEND}/internal/model-routes").respond(
        json=[
            {"role": "strategie_expert", "model": "qwen3.5", "options": {"think": False}},
            {"role": "redaction_cv", "model": "qwen3.5", "options": {"think": False}},
        ]
    )
    mock.post(f"{BACKEND}/internal/ai-tasks/lease").respond(200, json=task)
    chat = mock.post(f"{OLLAMA}/api/chat")
    chat.side_effect = [chat_stream(json.dumps(PLAN)), chat_stream(json.dumps(TEXT))]
    complete = mock.post(f"{BACKEND}/internal/ai-tasks/{task['id']}/complete").respond(204)

    make_worker(settings, backend, ollama).run_once()

    assert chat.call_count == 2, "un appel pour le plan, un pour la rédaction"
    prompts = [
        json.dumps(json.loads(call.request.content)["messages"], ensure_ascii=False) for call in chat.calls
    ]
    assert all("alex@example.org" not in p and "0600000000" not in p for p in prompts), (
        "identité jamais envoyée"
    )
    assert "Terraform" in prompts[0]
    assert "headline" in json.loads(chat.calls[0].request.content)["format"]["properties"]
    result = body(complete)["result"]
    assert result["cv"]["header"]["email"] == "alex@example.org"
    assert result["plan"]["headline"] == "Développeur Java en alternance"
    assert body(complete)["run"]["promptVersion"] == "cv-generate.v3"


def test_target_company_and_superlatives_are_checked_and_diplomas_are_not_skills() -> None:
    analysis = {**ANALYSIS, "company": "Exemple Assurances SA"}
    text = CvText.model_validate(
        {**TEXT, "summary": "Profil parfaitement adapté, passionné par les API REST en Java."}
    )
    cv = assemble(FULL_PROFILE, analysis, TargetPlan.model_validate(PLAN), text)
    messages = [c["message"] for c in cv["checks"] if c["level"] == "ATTENTION"]
    assert any("ne cite pas l'entreprise visée (Exemple Assurances SA)" in m for m in messages)
    assert any("« parfaitement »" in m for m in messages)
    skills = [i for g in cv["skills"] for i in g["items"]]
    assert "Bac +2" not in skills and "Alternance" not in skills, (
        "diplôme et contrat ne sont pas des compétences"
    )
    assert not any(a["text"] in ("Bac +2", "Alternance") for a in cv["added"])

    named = CvText.model_validate(
        {**TEXT, "summary": "Je souhaite rejoindre Exemple Assurances SA en alternance."}
    )
    cv = assemble(FULL_PROFILE, analysis, TargetPlan.model_validate(PLAN), named)
    assert not any("entreprise visée" in c["message"] for c in cv["checks"])


def test_agent_text_never_keeps_long_dashes() -> None:
    text = CvText.model_validate(
        {**TEXT, "title": "Administrateur systèmes — alternance", "summary": "Sécurité – réseaux—systèmes."}
    )
    cv = assemble(FULL_PROFILE, ANALYSIS, TargetPlan.model_validate(PLAN), text)
    rendered = json.dumps(
        {k: cv[k] for k in ("title", "summary", "experiences", "skills")}, ensure_ascii=False
    )
    assert "—" not in rendered and "–" not in rendered
    assert cv["title"] == "Administrateur systèmes, alternance"
    assert cv["summary"] == "Sécurité, réseaux-systèmes."
