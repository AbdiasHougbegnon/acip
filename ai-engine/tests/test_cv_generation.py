"""Génération du CV : deux appels (plan puis rédaction), faits verrouillés insérés par le code, ajouts signalés."""

import json

from conftest import BACKEND, OLLAMA, chat_stream, leased_task
from test_match import ANALYSIS, PROFILE
from test_worker import body, make_worker

from acip_ai.crews.cover_letter import LetterText, assemble_letter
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


def test_invented_diplomas_and_certifications_are_removed_never_blocking() -> None:
    cv = assemble(FULL_PROFILE, ANALYSIS, TargetPlan.model_validate(PLAN), CvText.model_validate(TEXT))
    messages = [(c["level"], c["message"]) for c in cv["checks"]]
    assert {level for level, _ in messages} == {"ATTENTION"}, "rien ne bloque un CV"
    assert any("retirée" in m and "Bac+8" in m for _, m in messages)
    assert any("retirée" in m and "certification" in m for _, m in messages)
    written = cv["summary"] + " ".join(b for e in cv["experiences"] for b in e["bullets"])
    assert cv["summary"] and "Bac+8" not in written and "ertifi" not in written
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
    chat.side_effect = [
        chat_stream(json.dumps(PLAN)),
        chat_stream(json.dumps(TEXT)),
        chat_stream(json.dumps(LETTER)),
    ]
    complete = mock.post(f"{BACKEND}/internal/ai-tasks/{task['id']}/complete").respond(204)

    make_worker(settings, backend, ollama).run_once()

    assert chat.call_count == 3, "plan, rédaction du CV, puis lettre"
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
    assert body(complete)["run"]["promptVersion"] == "cv-generate.v7"
    letter = result["cv"]["letter"]
    assert letter["salutation"] == "Madame, Monsieur," and letter["signature"] == "Alex Démo"
    assert letter["header"]["email"] == "alex@example.org", "coordonnées insérées par le code"
    assert "—" not in letter["body"], "aucun tiret long"
    assert "API REST" in prompts[2], "la lettre part du CV et de l'offre"


LETTER = {
    "paragraphs": [
        "Je souhaite rejoindre Exemple SA comme Développeur Java en alternance — un poste au cœur de vos API.",
        "Chez mon employeur précédent, j'ai développé des API REST en Java et Spring Boot.",
        "Je vous apporterai ma rigueur et mon goût des tests automatisés.",
    ]
}


def test_letter_is_built_by_code_and_checked() -> None:
    cv = assemble(FULL_PROFILE, ANALYSIS, TargetPlan.model_validate(PLAN), CvText.model_validate(TEXT))
    text = LetterText.model_validate(
        {"paragraphs": ["Ma candidature, parfaitement adaptée, pour ce poste.", "Titulaire d'un Bac+8."]}
    )
    letter = assemble_letter(FULL_PROFILE, {**ANALYSIS, "company": "Exemple SA"}, cv, text)
    messages = [(c["level"], c["message"]) for c in letter["checks"]]
    assert ("ATTENTION", "La lettre ne cite pas l'entreprise visée (Exemple SA).") in messages
    assert any("retirée" in m and "Bac+8" in m for _, m in messages) and "Bac+8" not in letter["body"]
    assert any("parfaitement" in m for _, m in messages)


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


def test_missing_technical_terms_are_added_to_skills_and_flagged() -> None:
    from acip_ai.crews.cv_generation import ensure_skills

    cv = assemble(FULL_PROFILE, ANALYSIS, TargetPlan.model_validate(PLAN), CvText.model_validate(TEXT))
    report = {"correctable": [{"section": "skills", "terms": ["DNS", "DHCP", "Java", "Bac+5"]}]}
    ensure_skills(cv, report)
    group = next(g for g in cv["skills"] if g["category"] == "Compétences techniques")
    assert group["items"] == ["DNS", "DHCP"], "Java déjà présent, Bac+5 n'est pas une compétence"
    assert {"DNS", "DHCP"} <= {a["text"] for a in cv["added"]}


def test_title_follows_the_offer_title_when_they_share_no_word() -> None:
    from acip_ai.crews.cv_generation import aligned_title

    assert aligned_title(
        "Ingénieur SI, cybersécurité et IA", "Administrateur Systèmes (H/F)", "ALTERNANCE"
    ) == ("Administrateur Systèmes en alternance")
    assert aligned_title("Administrateur systèmes et réseaux", "Alternance Administrateur Systèmes") == (
        "Administrateur systèmes et réseaux"
    ), "titre déjà aligné : gardé"


def test_offer_title_noise_is_removed_and_missing_keywords_are_placed() -> None:
    from acip_ai.crews.cv_generation import aligned_title, ensure_keywords

    assert aligned_title("Ingénieur IA", "Alternance Administrateur Systèmes - Paris", "ALTERNANCE") == (
        "Administrateur Systèmes en alternance"
    )
    cv = {
        "title": "Administrateur Systèmes en alternance",
        "summary": "",
        "experiences": [],
        "projects": [],
        "skills": [{"category": "Systèmes", "items": ["Linux"]}],
        "added": [],
    }
    report = {
        "correctable": [
            {
                "reason": "Mots-clés de l'offre absents du CV",
                "terms": [
                    "cybersécurité",
                    "programme interne",
                    "Administrateur systèmes et réseaux",
                    "organisé",
                    "Linux",
                ],
            }
        ]
    }
    analysis = {
        "contractType": "ALTERNANCE",
        "requirements": [
            {"text": "Être organisé et rigoureux", "category": "COMPORTEMENTALE"},
            {"text": "Notions de cybersécurité", "category": "TECHNIQUE"},
        ],
    }
    ensure_keywords(cv, report, analysis)
    assert cv["title"] == "Administrateur systèmes et réseaux en alternance"
    groups = {g["category"]: g["items"] for g in cv["skills"]}
    assert groups["Savoir-être"] == ["Organisé"]
    assert groups["Compétences techniques"] == ["cybersécurité"]
    assert {a["text"] for a in cv["added"]} == {"cybersécurité", "organisé"}


def test_lab_mode_builds_a_fictional_profile_and_marks_the_cv(mock, settings, backend, ollama) -> None:
    synthetic = {
        "identity": {"firstName": "Jean", "lastName": "Réel", "email": "vrai@exemple.org"},
        "education": [
            {
                "school": "Polytechnique",
                "degree": "Diplôme d'ingénieur",
                "degreeLevel": "Bac+5",
                "startDate": "2024-09",
                "endDate": "2027-06",
            }
        ],
        "certifications": [],
        "experiences": [
            {
                "company": "Démo SAS",
                "title": "Développeur",
                "contractType": "STAGE",
                "startDate": "2025-02",
                "endDate": "2025-07",
                "missions": ["API REST en Java"],
            }
        ],
        "projects": [],
        "skills": [{"name": "Java"}],
        "languages": [],
        "preferences": {},
        "questions": [],
    }
    plan = {**PLAN, "experienceIds": ["x1"]}
    text = {
        **TEXT,
        "experiences": [{"id": "x1", "title": "Développeur Java", "bullets": ["API REST en Java"]}],
    }
    task = leased_task("cv.generate", {"lab": True, "analysis": ANALYSIS, "match": {}})
    mock.get(f"{BACKEND}/internal/model-routes").respond(
        json=[
            {"role": "strategie_expert", "model": "qwen3.5", "options": {"think": False}},
            {"role": "redaction_cv", "model": "qwen3.5", "options": {"think": False}},
        ]
    )
    mock.post(f"{BACKEND}/internal/ai-tasks/lease").respond(200, json=task)
    chat = mock.post(f"{OLLAMA}/api/chat")
    chat.side_effect = [
        chat_stream(json.dumps(synthetic)),
        chat_stream(json.dumps(plan)),
        chat_stream(json.dumps(text)),
        chat_stream(json.dumps(LETTER)),
    ]
    complete = mock.post(f"{BACKEND}/internal/ai-tasks/{task['id']}/complete").respond(204)

    make_worker(settings, backend, ollama).run_once()

    result = body(complete)["result"]
    assert result["cv"]["lab"] is True
    assert result["cv"]["header"]["lastName"] == "Fictif", "identité fictive posée par le code"
    profile = result["syntheticProfile"]
    assert profile["synthetic"] is True
    assert profile["education"][0]["school"] == "École Fictive Polytechnique"
    assert result["cv"]["experiences"][0]["company"] == "Entreprise Fictive Démo SAS"


def test_a_title_sharing_one_word_out_of_two_is_replaced() -> None:
    from acip_ai.crews.cv_generation import aligned_title

    assert (
        aligned_title(
            "Ingénieur Systèmes d'Information, Cybersécurité et IA",
            "Alternance Administrateur Systèmes - Paris H/F",
            "ALTERNANCE",
        )
        == "Administrateur Systèmes en alternance"
    )
