"""Les 10 tests ATS : calculés par le code, verdict reproductible, échecs corrigeables distingués des faits verrouillés."""

import copy
import json

from conftest import BACKEND, OLLAMA, chat_stream, leased_task
from test_cv_generation import FULL_PROFILE, PLAN
from test_worker import body, make_worker

from acip_ai.pipelines.ats import cv_passages, evaluate

CV = {
    "header": {"firstName": "Alex", "lastName": "Démo", "email": "alex@example.org", "phone": "0600000000"},
    "title": "Développeur Java en alternance",
    "summary": "Développeur Java en alternance chez Exemple SA, API REST en Java et Spring Boot avec SQL.",
    "experiences": [
        {
            "id": "x1",
            "company": "Démo SAS",
            "title": "Développeur back-end",
            "bullets": [
                "Développement d'API REST en Java et Spring Boot avec une base SQL",
                "Écriture de tests automatisés JUnit",
            ],
        }
    ],
    "projects": [],
    "education": [{"degree": "Cycle ingénieur", "degreeLevel": "Bac+5"}],
    "skills": [{"category": "Développement", "items": ["Java", "Spring Boot", "SQL", "JUnit"]}],
}
ANALYSIS = {
    "company": "Exemple SA",
    "missions": ["Développer des API REST en Java"],
    "requirements": [
        {"text": "Java", "category": "TECHNIQUE", "mandatory": True, "importance": 3},
        {"text": "SQL", "category": "TECHNIQUE", "mandatory": True, "importance": 2},
        {"text": "Bac+5 en informatique", "category": "DIPLOME", "mandatory": True, "importance": 3},
    ],
    "keywords": [
        {"term": "Java", "weight": 10, "mandatory": True},
        {"term": "SQL", "weight": 6, "mandatory": True},
        {"term": "Spring Boot", "weight": 5, "mandatory": False},
    ],
}
MATCH = {"conditions": [{"key": "contract", "status": "OK"}], "blocking": []}
PDF_TEXT = (
    "Alex Démo alex@example.org 0600000000 PROFIL ... EXPÉRIENCE PROFESSIONNELLE Développeur back-end | Démo SAS "
    "FORMATION Cycle ingénieur COMPÉTENCES Java, Spring Boot, SQL " + "texte " * 80
)
RENDERED = {
    "pdfText": PDF_TEXT,
    "docxText": PDF_TEXT,
    "pdfPages": 1,
    "docxHeaderFooterChars": 0,
    "docxTables": 0,
}


def vectors_all_close(cv, analysis) -> list[list[float]]:
    """Tous les textes identiques : chaque exigence et chaque mission a un passage proche (cosinus 1)."""
    n = len(analysis["requirements"]) + len(analysis["missions"]) + len(cv_passages(cv))
    return [[1.0, 0.0] for _ in range(n)]


def run(cv=CV, analysis=ANALYSIS, match=MATCH, rendered=RENDERED, vectors=None, letter=None):
    return evaluate(
        cv,
        analysis,
        match,
        rendered,
        cv_passages(cv),
        vectors if vectors is not None else vectors_all_close(cv, analysis),
        letter,
    )


def by_id(report):
    return {t["id"]: t for t in report["tests"]}


LETTER_BODY = (
    "Je souhaite rejoindre Exemple SA comme Développeur Java en alternance. "
    + "J'ai développé des API REST en Java et Spring Boot avec une base SQL, testées avec JUnit. " * 12
)
LETTER = {"body": LETTER_BODY}


def test_a_good_cv_and_letter_pass_the_ten_tests() -> None:
    report = run(letter=LETTER)
    tests = by_id(report)
    assert [t for t in tests.values() if t["applicable"] and not t["passed"]] == []
    assert report["applicable"] == 10 and report["passed"] == 10
    assert len(report["tests"]) == 10


def test_without_a_letter_t9_is_not_applicable() -> None:
    report = run()
    assert by_id(report)["T9"]["applicable"] is False and report["applicable"] == 9


def test_a_letter_claiming_skills_absent_from_the_cv_fails_t9() -> None:
    analysis = {
        **ANALYSIS,
        "keywords": [*ANALYSIS["keywords"], {"term": "Kubernetes", "weight": 4, "mandatory": False}],
    }
    letter = {"body": LETTER_BODY + " Je déploie aussi sur Kubernetes."}
    t9 = by_id(run(analysis=analysis, letter=letter))["T9"]
    assert not t9["passed"]
    failure = next(f for f in t9["failures"] if "absentes du CV" in f["reason"])
    assert failure["correctable"] and failure["section"] == "letter" and failure["terms"] == ["Kubernetes"]


def test_a_letter_without_the_company_fails_t9() -> None:
    t9 = by_id(run(letter={"body": LETTER_BODY.replace("Exemple SA", "votre entreprise")}))["T9"]
    assert not t9["passed"] and any("entreprise" in f["reason"] for f in t9["failures"])


def test_two_pages_fail_the_format_test_with_a_correctable_length_failure() -> None:
    tests = by_id(run(rendered={**RENDERED, "pdfPages": 2}))
    assert not tests["T7"]["passed"]
    assert tests["T7"]["failures"][0]["section"] == "length" and tests["T7"]["failures"][0]["correctable"]


def test_missing_keywords_are_correctable_and_listed() -> None:
    cv = copy.deepcopy(CV)
    cv["summary"] = "Développeur Java en alternance chez Exemple SA."
    cv["experiences"][0]["bullets"] = ["Développement d'API REST en Java"]
    cv["skills"] = [{"category": "Développement", "items": ["Java"]}]
    tests = by_id(run(cv=cv))
    assert tests["T2"]["score"] <= 60, "mot-clé obligatoire (SQL) absent : plafond"
    assert tests["T2"]["failures"][0]["correctable"] and "SQL" in tests["T2"]["failures"][0]["terms"]
    assert not tests["T4"]["passed"] and "SQL" in tests["T4"]["failures"][0]["terms"]


def test_locked_facts_are_never_marked_correctable() -> None:
    cv = {**CV, "education": [{"degree": "Licence", "degreeLevel": "Bac+3"}]}
    tests = by_id(run(cv=cv, match={"conditions": [], "blocking": ["Bac+5 en informatique"]}))
    assert not tests["T6"]["passed"] and tests["T6"]["failures"][0]["correctable"] is False
    assert not tests["T10"]["passed"] and tests["T10"]["failures"][0]["correctable"] is False


def test_scores_are_reproducible() -> None:
    assert run() == run()


def test_optimizer_rewrites_targets_and_shortens_when_too_long(mock, settings, backend, ollama) -> None:
    cv = {**CV, "experiences": [{**CV["experiences"][0], "id": "x1"}], "projects": []}
    report = {
        "correctable": [
            {
                "reason": "Le CV fait 2 pages",
                "hint": "Réduire",
                "terms": [],
                "section": "length",
                "correctable": True,
            },
            {
                "reason": "Mots-clés absents",
                "hint": "Intégrer",
                "terms": ["Kubernetes"],
                "section": "experiences",
                "correctable": True,
            },
        ]
    }
    task = leased_task(
        "cv.optimize",
        {
            "profile": FULL_PROFILE,
            "analysis": {
                **ANALYSIS,
                "keywords": [*ANALYSIS["keywords"], {"term": "Kubernetes", "weight": 4, "mandatory": False}],
            },
            "cv": cv,
            "report": report,
            "plan": PLAN,
        },
    )
    mock.get(f"{BACKEND}/internal/model-routes").respond(
        json=[{"role": "redaction_cv", "model": "qwen3.5", "options": {"think": False}}]
    )
    mock.post(f"{BACKEND}/internal/ai-tasks/lease").respond(200, json=task)
    answer = {
        "title": "Développeur Java en alternance",
        "summary": "Développeur Java en alternance chez Exemple SA.",
        "experiences": [
            {
                "id": "x1",
                "title": "Développeur back-end",
                "bullets": [
                    "API REST en Java",
                    "Tests JUnit",
                    "Déploiement sur Kubernetes",
                    "Revue de code",
                    "Documentation",
                ],
            }
        ],
        "projects": [],
        "skillGroups": [{"category": "Développement", "items": ["Java", "Kubernetes"]}],
    }
    chat = mock.post(f"{OLLAMA}/api/chat")
    chat.side_effect = [
        chat_stream(json.dumps(answer)),
        chat_stream(json.dumps({"paragraphs": ["Je rejoins Exemple SA avec Java et Kubernetes."]})),
    ]
    complete = mock.post(f"{BACKEND}/internal/ai-tasks/{task['id']}/complete").respond(204)

    make_worker(settings, backend, ollama).run_once()

    prompt = json.dumps(json.loads(chat.calls[0].request.content)["messages"], ensure_ascii=False)
    assert "Kubernetes" in prompt and "alex@example.org" not in prompt
    new_cv = body(complete)["result"]["cv"]
    assert len(new_cv["experiences"][0]["bullets"]) == 3, "trop long : 3 réalisations au plus"
    assert new_cv["experiences"][0]["company"] == "Démo SAS", "faits verrouillés repris du profil"
    assert any(a["text"] == "Kubernetes" for a in new_cv["added"])
    assert body(complete)["run"]["promptVersion"] == "cv-optimize.v5"
    assert new_cv["letter"]["paragraphs"], "CV sans lettre : la lettre est écrite après l'optimisation"


def test_optimizer_rewrites_only_the_letter_when_only_t9_fails(mock, settings, backend, ollama) -> None:
    cv = {**CV, "letter": {"body": "Ancienne lettre"}}
    report = {
        "correctable": [
            {
                "reason": "La lettre ne cite pas l'entreprise",
                "hint": "Citer Exemple SA",
                "terms": [],
                "section": "letter",
                "correctable": True,
            }
        ]
    }
    task = leased_task(
        "cv.optimize",
        {"profile": FULL_PROFILE, "analysis": ANALYSIS, "cv": cv, "report": report, "plan": PLAN},
    )
    mock.get(f"{BACKEND}/internal/model-routes").respond(
        json=[{"role": "redaction_cv", "model": "qwen3.5", "options": {"think": False}}]
    )
    mock.post(f"{BACKEND}/internal/ai-tasks/lease").respond(200, json=task)
    chat = mock.post(f"{OLLAMA}/api/chat").mock(
        return_value=chat_stream(json.dumps({"paragraphs": ["Je rejoins Exemple SA."]}))
    )
    complete = mock.post(f"{BACKEND}/internal/ai-tasks/{task['id']}/complete").respond(204)

    make_worker(settings, backend, ollama).run_once()

    assert chat.call_count == 1, "un seul appel : la lettre"
    assert "Citer Exemple SA" in json.dumps(
        json.loads(chat.calls[0].request.content)["messages"], ensure_ascii=False
    )
    new_cv = body(complete)["result"]["cv"]
    assert new_cv["summary"] == CV["summary"], "le CV n'est pas touché"
    assert new_cv["letter"]["paragraphs"] == ["Je rejoins Exemple SA."]


def test_diploma_keywords_are_met_by_a_higher_level_and_generic_terms_do_not_count() -> None:
    analysis = {
        **ANALYSIS,
        "keywords": [
            *ANALYSIS["keywords"],
            {"term": "Bac +3", "weight": 10, "mandatory": True},
            {"term": "Alternance", "weight": 9, "mandatory": False},
        ],
    }
    t2 = by_id(run(analysis=analysis))["T2"]
    assert t2["passed"] and t2["score"] == 100, (
        "Bac+5 dans le CV couvre « Bac +3 » ; « Alternance » ne compte pas"
    )


def test_only_the_main_missions_are_required() -> None:
    analysis = {
        **ANALYSIS,
        "missions": ["Développer des API REST en Java"] + [f"Mission secondaire {i}" for i in range(12)],
    }
    cv = CV
    n = len(analysis["requirements"]) + len(analysis["missions"]) + len(cv_passages(cv))
    vectors = [[1.0, 0.0] for _ in range(n)]
    for i in range(
        len(analysis["requirements"]) + 1, len(analysis["requirements"]) + len(analysis["missions"])
    ):
        vectors[i] = [0.0, 1.0]  # missions secondaires sans passage proche
    t5 = by_id(run(analysis=analysis, vectors=vectors))["T5"]
    assert "1/8 missions principales" in t5["details"], "seules les 8 premières missions comptent"


def test_t4_counts_each_term_and_an_or_list_needs_only_one() -> None:
    from acip_ai.pipelines.ats import t4_technical

    requirements = [
        {"text": "Scripts en PowerShell, Python ou Bash", "category": "TECHNIQUE"},
        {"text": "Bases réseau (DNS, DHCP)", "category": "TECHNIQUE"},
    ]
    keywords = [{"term": t} for t in ("PowerShell", "Python", "Bash", "DNS", "DHCP")]
    cv = {
        "skills": [{"category": "Outils", "items": ["Bash", "DNS"]}],
        "experiences": [{"bullets": ["Scripts Bash", "Configuration DNS"]}],
    }
    t4 = t4_technical(requirements, keywords, cv)
    assert t4["score"] == 75, "1 groupe sur 1 pour les scripts, 1 terme sur 2 pour le réseau"
    assert t4["failures"][0]["terms"] == ["DHCP"]


def test_optimizer_adds_one_bullet_per_missing_term_group(mock, settings, backend, ollama) -> None:
    analysis = {
        **ANALYSIS,
        "requirements": [{"text": "Bases réseau (DNS, DHCP)", "category": "TECHNIQUE", "mandatory": True}],
        "keywords": [{"term": "DNS", "weight": 5}, {"term": "DHCP", "weight": 5}],
    }
    cv = {
        **CV,
        "experiences": [{**CV["experiences"][0], "id": "x1"}],
        "projects": [],
        "letter": {"body": "x"},
    }
    report = {
        "correctable": [
            {
                "reason": "Compétences techniques",
                "hint": "",
                "terms": ["DNS", "DHCP"],
                "section": "skills",
                "correctable": True,
            }
        ]
    }
    task = leased_task(
        "cv.optimize",
        {"profile": FULL_PROFILE, "analysis": analysis, "cv": cv, "report": report, "plan": PLAN},
    )
    mock.get(f"{BACKEND}/internal/model-routes").respond(
        json=[{"role": "redaction_cv", "model": "qwen3.5", "options": {"think": False}}]
    )
    mock.post(f"{BACKEND}/internal/ai-tasks/lease").respond(200, json=task)
    rewrite = {
        "title": "Administrateur systèmes",
        "summary": "Alternance chez Exemple SA.",
        "experiences": [{"id": "x1", "title": "Technicien", "bullets": ["Support utilisateurs"]}],
        "projects": [],
        "skillGroups": [{"category": "Réseau", "items": ["DNS", "DHCP"]}],
    }
    fixes = {
        "bullets": [
            {"need": "b1", "experienceId": "x1", "bullet": "Configuration des services DNS et DHCP du site"}
        ]
    }
    chat = mock.post(f"{OLLAMA}/api/chat")
    chat.side_effect = [chat_stream(json.dumps(rewrite)), chat_stream(json.dumps(fixes))]
    complete = mock.post(f"{BACKEND}/internal/ai-tasks/{task['id']}/complete").respond(204)

    make_worker(settings, backend, ollama).run_once()

    assert chat.call_count == 2, "réécriture puis réalisations ciblées ; la lettre est gardée"
    new_cv = body(complete)["result"]["cv"]
    assert new_cv["experiences"][0]["bullets"][0] == "Configuration des services DNS et DHCP du site"
    assert any(a["kind"] == "MISSION" and a["terms"] == ["DNS", "DHCP"] for a in new_cv["added"])
    assert new_cv["letter"] == {"body": "x"}


def test_t9_compares_the_letter_with_the_cleaned_offer_title() -> None:
    analysis = {**ANALYSIS, "title": "Alternance Développeur Java - Nanterre H/F"}
    t9 = by_id(run(analysis=analysis, letter=LETTER))["T9"]
    assert t9["passed"], t9["failures"]


def test_superlatives_in_the_letter_are_a_correctable_t9_failure() -> None:
    letter = {
        **LETTER,
        "checks": [
            {"level": "ATTENTION", "where": "Lettre", "message": "Superlatif à éviter (« parfaitement »)"}
        ],
    }
    t9 = by_id(run(letter=letter))["T9"]
    assert not t9["passed"]
    assert any(f["reason"] == "Superlatifs dans la lettre" and f["correctable"] for f in t9["failures"])
