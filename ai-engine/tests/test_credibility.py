"""Un CV rempli des mots de l'offre ne doit ni être produit, ni être bien noté ; le contrat est celui de l'offre."""

import copy

from test_ats import ANALYSIS as ATS_ANALYSIS
from test_ats import CV, LETTER, by_id, run
from test_cv_generation import FULL_PROFILE, PLAN, TEXT
from test_match import ANALYSIS, PROFILE

from acip_ai.crews.cover_letter import LetterText, assemble_letter, contract_rule
from acip_ai.crews.cv_generation import (
    CvText,
    TargetPlan,
    _refresh_checks,
    aligned_title,
    assemble,
    ensure_keywords,
    exact_master,
    false_claim,
    hiring_company,
    past_title,
    real_missions,
    without_company,
)
from acip_ai.crews.job_intelligence import AnalysisDraft, finalize
from acip_ai.facts import _level
from acip_ai.keywords import (
    clean_term,
    contract_from_text,
    expected_keywords,
    is_phrase,
    without_alternance,
    without_seniority,
    wrong_contract,
)
from acip_ai.pipelines.ats import credibility, requirement_groups
from acip_ai.pipelines.match import check_conditions
from acip_ai.text import copied_run, has_term

SENTENCE = "Connaissance des architectures de modèles et d'au moins un framework d'apprentissage profond"
OFFER = {
    "title": "Ingénieur en informatique H/F",
    "company": "Exemple SA",
    "contractType": "CDI",
    "missions": ["Déployer des services de calcul"],
    "requirements": [
        {"text": "Conteneurisation (Docker, Kubernetes, ...)", "category": "TECHNIQUE", "mandatory": True},
        {"text": SENTENCE + " (PyTorch, JAX, ...)", "category": "TECHNIQUE", "mandatory": True},
        {"text": "Anglais à l'écrit comme à l'oral", "category": "LANGUE", "mandatory": False},
    ],
    "keywords": [
        {"term": "Docker", "weight": 6, "mandatory": True},
        {"term": "DGX", "weight": 9, "mandatory": False},
        {"term": "Direction des Grands Projets", "weight": 9, "mandatory": False},
        {"term": "Bonne maîtrise de l'écosystème Linux", "weight": 6, "mandatory": True},
        {"term": "écosystème Linux", "weight": 3, "mandatory": False},
    ],
    "employerTerms": ["DGX", "Direction des Grands Projets"],
}


def cv_for(offer: dict, **text) -> dict:
    return assemble(
        FULL_PROFILE, offer, TargetPlan.model_validate(PLAN), CvText.model_validate({**TEXT, **text})
    )


def test_short_terms_must_be_whole_words() -> None:
    assert not has_term("infrastructures et médias", "AST") and not has_term("médias", "IA")
    assert (
        has_term("Solutions d'IA", "IA")
        and has_term("chaîne CI / CD", "CI/CD")
        and has_term("des APIs", "API")
    )
    assert has_term("bases PostgreSQL", "postgresql")


def test_keywords_keep_what_a_candidate_can_claim() -> None:
    assert [k["term"] for k in expected_keywords(OFFER)] == ["Docker", "écosystème Linux"]
    assert expected_keywords(OFFER)[1]["mandatory"] is True, "doublon fusionné : le plus exigeant l'emporte"
    assert clean_term("Très bonne maîtrise du langage Cypher") == "Cypher"
    assert clean_term("MySQL : niveau confirmé") == "MySQL"
    assert (
        is_phrase(SENTENCE)
        and is_phrase("Capacité à diagnostiquer")
        and not is_phrase("Red Hat Enterprise Linux")
    )


def test_requirement_sentences_are_never_demanded_word_for_word() -> None:
    keywords = expected_keywords(OFFER)
    assert requirement_groups(OFFER["requirements"][0], keywords) == [["Docker", "Kubernetes"]]
    assert requirement_groups(OFFER["requirements"][1], keywords) == [["PyTorch", "JAX"]]
    assert requirement_groups({"text": SENTENCE}, keywords) == []


def test_agent_skills_are_cleaned_and_never_repeated() -> None:
    groups = [
        {"category": "Outils", "items": ["Docker", "DGX", SENTENCE, "Français"]},
        {"category": "Autres", "items": ["docker", "Maîtrise de Linux", "Direction des Grands Projets"]},
    ]
    profile = {**FULL_PROFILE, "languages": [{"name": "Français", "level": "Bilingue"}]}
    text = CvText.model_validate({**TEXT, "skillGroups": groups})
    cv = assemble(profile, OFFER, TargetPlan.model_validate(PLAN), text)
    assert cv["skills"] == [
        {"category": "Outils", "items": ["Docker"]},
        {"category": "Autres", "items": ["Linux"]},
    ]


def test_code_adds_only_skills_named_by_a_technical_requirement() -> None:
    cv = {"title": "T", "summary": "", "experiences": [], "projects": [], "skills": [], "added": []}
    terms = ["Kubernetes", "DGX", SENTENCE, "services de calcul"]
    report = {"correctable": [{"reason": "Mots-clés de l'offre absents du CV", "terms": terms}]}
    ensure_keywords(cv, report, OFFER)
    assert cv["skills"] == [{"category": "Compétences techniques", "items": ["Kubernetes"]}]


def test_a_stuffed_cv_fails_the_relevance_test() -> None:
    stuffed = copy.deepcopy(CV)
    stuffed["skills"][0]["items"] += ["Programme Orion", SENTENCE, "java"]
    analysis = {**ATS_ANALYSIS, "employerTerms": ["Programme Orion"]}
    assert by_id(run(analysis=analysis))["T8"]["passed"]
    t8 = by_id(run(cv=stuffed, analysis=analysis))["T8"]
    assert not t8["passed"] and t8["score"] <= 50
    reasons = " ".join(f["reason"] for f in t8["failures"])
    assert "employeur" in reasons and "Phrases" in reasons and "répétées" in reasons
    assert all(f["correctable"] for f in t8["failures"])


def test_alternance_is_written_only_for_an_alternance() -> None:
    assert (
        aligned_title("Développeur Java en alternance", "Développeur Java H/F", "CDI") == "Développeur Java"
    )
    assert aligned_title("Ingénieur IA", "Administrateur Systèmes", "STAGE") == "Administrateur Systèmes"
    cv = cv_for({**ANALYSIS, "contractType": "CDI"})
    assert cv["title"] == "Développeur Java / Spring Boot" and cv["alternance"]["rhythm"] is None
    text = LetterText.model_validate({"paragraphs": ["Je rejoins Exemple SA."]})
    subjects = {
        c: assemble_letter(FULL_PROFILE, {**OFFER, "contractType": c}, cv, text)["subject"]
        for c in ("ALTERNANCE", "STAGE", "CDI")
    }
    assert subjects == {
        "ALTERNANCE": "Candidature en alternance : Ingénieur en informatique",
        "STAGE": "Candidature pour un stage : Ingénieur en informatique",
        "CDI": "Candidature : Ingénieur en informatique",
    }
    assert "N'écris jamais « alternance »" in contract_rule("CDI")


def test_wrong_contract_fails_the_letter_and_the_cv() -> None:
    analysis = {**ATS_ANALYSIS, "contractType": "CDI"}
    tests = by_id(run(analysis=analysis, letter=LETTER))
    assert not tests["T9"]["passed"] and any("alternance" in f["reason"] for f in tests["T9"]["failures"])
    assert not tests["T8"]["passed"]


def test_stage_and_jobs_are_wanted_contracts_and_rhythm_is_only_for_alternance() -> None:
    for contract in ("STAGE", "CDI", "CDD", "ALTERNANCE"):
        rows = {c["key"]: c for c in check_conditions(PROFILE, {"contractType": contract})}
        assert rows["contract"]["status"] == "OK"
        assert ("rhythm" in rows) == (contract == "ALTERNANCE")


def test_analysis_rejects_an_invented_rhythm_and_finds_the_contract() -> None:
    stage = "Stage de six mois. Chef de projet, télétravail deux jours."
    draft = AnalysisDraft(title="Chef de projet", contract_type="STAGE", rhythm="3 semaines / 1 semaine")
    assert finalize(draft, stage)["rhythm"] is None
    invented = AnalysisDraft(contract_type="ALTERNANCE", rhythm="3 semaines / 1 semaine")
    assert finalize(invented, "Contrat en alternance à Paris.")["rhythm"] is None
    quoted = AnalysisDraft(contract_type="ALTERNANCE", rhythm="3 semaines / 1 semaine")
    text = "Alternance, rythme : 3 semaines en entreprise et 1 semaine à l'école."
    assert finalize(quoted, text)["rhythm"] == "3 semaines / 1 semaine"
    assert finalize(AnalysisDraft(contract_type="AUTRE"), "Poste en CDI à Lyon.")["contractType"] == "CDI"
    assert contract_from_text("CDI ou CDD") is None


def test_employer_terms_leave_the_keywords_unless_a_requirement_names_them() -> None:
    draft = AnalysisDraft(
        requirements=[{"text": "Docker", "category": "TECHNIQUE", "mandatory": True, "importance": 3}],
        keywords=["Docker", "DGX", "Linux"],
        employer_terms=["DGX", "Docker"],
    )
    analysis = finalize(draft, "La DGX recrute. Docker et Linux.")
    assert analysis["employerTerms"] == ["DGX"]
    assert {k["term"] for k in analysis["keywords"]} == {"Docker", "Linux"}


def test_a_student_is_never_presented_as_senior() -> None:
    assert without_seniority("Ingénieur confirmé en IA") == "Ingénieur en IA"
    assert without_seniority("J'ai confirmé la livraison") == "J'ai confirmé la livraison"
    profile = {**FULL_PROFILE, "education": [{**FULL_PROFILE["education"][0], "endDate": "2999-09"}]}
    text = CvText.model_validate({**TEXT, "summary": "Ingénieur confirmé en Java avec 5 ans d'expérience."})
    cv = assemble(profile, ANALYSIS, TargetPlan.model_validate(PLAN), text)
    assert cv["summary"].startswith("Ingénieur en Java")
    assert any("Ancienneté" in c["message"] for c in cv["checks"]), "le nombre d'années reste signalé"


def test_languages_and_placeholders_are_not_achievements() -> None:
    bullets = ["Expression en anglais à l'écrit comme à l'oral", "Développement d'API REST en Java"]
    cv = cv_for(ANALYSIS, experiences=[{"id": "x1", "title": "Développeur", "bullets": bullets}])
    assert cv["experiences"][0]["bullets"] == ["Développement d'API REST en Java"]
    assert real_missions(["Missions non spécifiées dans le document", "Support"]) == ["Support"]


def test_master_1_is_bac_plus_4() -> None:
    assert _level("Master 1 informatique") == 4 and _level("Master") == 5 and _level("Bac+5") == 5


def test_deep_learning_is_not_an_apprenticeship() -> None:
    offer = (
        "Ingénieur IA. " + "Maîtrise d'un framework d'apprentissage profond et d'apprentissage automatique."
    )
    assert contract_from_text(offer) is None
    assert not wrong_contract("Modèles d'apprentissage profond", "CDI")
    assert without_alternance("Ingénieur apprentissage automatique") == "Ingénieur apprentissage automatique"
    assert contract_from_text("Contrat d'apprentissage de 12 mois à Lyon.") == "ALTERNANCE"
    late = "Ingénieur DevOps. " + "Missions variées. " * 30 + "Nous accueillons aussi des alternants."
    assert contract_from_text(late) is None, (
        "les autres recrutements de l'entreprise ne disent rien de ce poste"
    )


MISSION = "Développer des mécanismes de surveillance de l'utilisation des ressources et de caractérisation des travaux"


def test_a_sentence_copied_from_the_offer_is_found_but_not_a_job_title() -> None:
    assert copied_run(f"Chez Démo, {MISSION.lower()}.", [MISSION]).startswith("developper des mecanismes")
    assert copied_run("Développement d'une supervision des ressources avec Grafana", [MISSION]) is None
    assert copied_run(MISSION, []) is None and copied_run("", [MISSION]) is None


def test_missions_missing_from_the_profile_are_all_flagged_and_copies_fail_the_relevance_test() -> None:
    profile = {
        **FULL_PROFILE,
        "experiences": [{"id": "x1", "company": "Démo SAS", "startDate": "2025-02", "missions": []}],
    }
    offer = {**ANALYSIS, "missions": [MISSION]}
    text = CvText.model_validate(
        {
            "title": "Développeur",
            "summary": "Étudiant en informatique.",
            "experiences": [
                {
                    "id": "x1",
                    "title": "Stagiaire",
                    "bullets": [MISSION, "Rédaction de guides internes", "Gain de 30 %"],
                }
            ],
        }
    )
    cv = assemble(profile, offer, TargetPlan.model_validate({"headline": "", "angle": ""}), text)

    flagged = [a["text"] for a in cv["added"] if a["kind"] == "MISSION"]
    assert flagged == cv["experiences"][0]["bullets"], "chaque mission écrite par ACIP est à confirmer"
    messages = " ".join(c["message"] for c in cv["checks"])
    assert "recopié de l'offre" in messages and "Chiffre absent" in messages
    assert any("recopiés" in f["reason"] for f in credibility(cv, offer))


def test_a_rewrite_is_kept_only_if_it_no_longer_copies(monkeypatch) -> None:
    from types import SimpleNamespace

    from acip_ai.crews import cv_generation as gen

    offer = {**ANALYSIS, "missions": [MISSION]}
    text = CvText.model_validate(
        {
            "title": "Développeur",
            "summary": f"Je veux {MISSION}.",
            "experiences": [
                {"id": "x1", "title": "Stagiaire", "bullets": [MISSION, "Rédaction de guides internes"]}
            ],
        }
    )
    cv = assemble(FULL_PROFILE, offer, TargetPlan.model_validate({"headline": "", "angle": ""}), text)
    answer = gen.RewrittenTexts.model_validate(
        {
            "texts": [
                {"id": "accroche", "text": f"Encore {MISSION}"},
                {"id": "e0-0", "text": "Mise en place d'un suivi des serveurs pour repérer les surcharges"},
                {"id": "e0-1", "text": "Ligne qui n'était pas à réécrire"},
            ]
        }
    )
    monkeypatch.setattr(gen, "Agent", lambda **_: None)
    monkeypatch.setattr(gen, "Task", lambda **_: SimpleNamespace(output=SimpleNamespace(pydantic=answer)))
    monkeypatch.setattr(gen, "Crew", lambda **_: SimpleNamespace(kickoff=lambda: None))
    monkeypatch.setattr(gen.OllamaCrewLLM, "for_route", lambda *_, **__: SimpleNamespace(calls=["appel"]))

    assert gen.rewrite_copied(None, None, cv, FULL_PROFILE, offer) == ["appel"]
    assert cv["experiences"][0]["bullets"] == [
        "Mise en place d'un suivi des serveurs pour repérer les surcharges",
        "Rédaction de guides internes",
    ]
    assert MISSION in cv["summary"], "une réécriture qui recopie encore est refusée"
    assert any(c["where"] == "Accroche" and "recopié" in c["message"] for c in cv["checks"])


def test_the_hiring_company_never_appears_in_a_past_experience() -> None:
    for text, expected in (
        ("Tests de l'assistant IA chez Démo Conseil.", "Tests de l'assistant IA."),
        ("Routines pour répondre à Démo Conseil aux demandes", "Routines pour répondre aux demandes"),
        (
            "Contrôles pour Démo Conseil, afin de protéger les données",
            "Contrôles, afin de protéger les données",
        ),
        ("Outils de l'équipe Démo Conseil", "Outils"),
    ):
        assert without_company(text, "Démo Conseil") == expected
    offer = {**ANALYSIS, "company": "Démo Conseil"}
    text = CvText.model_validate(
        {
            "title": "Développeur",
            "summary": "Je souhaite rejoindre Démo Conseil.",
            "experiences": [
                {"id": "x1", "title": "Stagiaire", "bullets": ["Suivi des tests chez Démo Conseil"]}
            ],
        }
    )
    cv = assemble(FULL_PROFILE, offer, TargetPlan.model_validate({"headline": "", "angle": ""}), text)
    assert cv["experiences"][0]["bullets"] == ["Suivi des tests"] and "Démo Conseil" in cv["summary"]
    cv["experiences"][0]["bullets"] = ["Suivi des tests chez Démo Conseil", "Rédaction de guides"]
    _refresh_checks(cv, FULL_PROFILE, offer)
    _refresh_checks(cv, FULL_PROFILE, offer)
    assert cv["experiences"][0]["bullets"] == ["Rédaction de guides"]
    assert sum("entreprise qui recrute" in c["message"] for c in cv["checks"]) == 1, "signalé une fois"
    past = {**FULL_PROFILE, "experiences": [{"id": "x1", "company": "Démo Conseil"}]}
    assert hiring_company(past, offer) is None, "sauf si le candidat y a vraiment travaillé"


def test_degrees_and_mission_fragments_are_not_skills_and_titles_are_tidy() -> None:
    assert clean_term("Bon niveau en programmation Python") == "Python"
    assert clean_term("Intérêt pour le NLP") == "NLP"
    assert is_phrase("Choix des outils du MCP")
    assert _level("Élève ingénieur 3e année ou M2") == 5
    offer = {
        "requirements": [
            {"text": "Élève ingénieur ou M2, mathématiques appliquées", "category": "DIPLOME"},
            {"text": "Bon niveau en Python", "category": "TECHNIQUE"},
        ],
        "keywords": [{"term": t} for t in ("M2", "mathématiques appliquées", "Python")],
    }
    assert [k["term"] for k in expected_keywords(offer)] == ["Python"]
    posting = "Stagiaire ai Engineer - Llm et Systèmes Intelligents H/F"
    assert (
        aligned_title("Stagiaire ai Engineer - Llm et Systèmes Intelligents", posting, "STAGE")
        == "AI Engineer"
    )


def test_a_real_certification_is_recognised_without_its_parenthesis() -> None:
    profile = {**FULL_PROFILE, "certifications": [{"name": "DémoCert (parcours sécurité)"}]}
    assert false_claim("Ma certification DémoCert me permet de comprendre ces enjeux.", profile) is None
    assert false_claim("Je suis certifié AutreCert.", profile) == "certification absente de ton profil"


def test_job_title_fragments_and_contract_words_stay_out() -> None:
    offer = {
        "title": "Stagiaire ai Engineer - Llm et Systèmes Intelligents H/F",
        "requirements": [{"text": "Bon niveau en Python", "category": "TECHNIQUE"}],
        "keywords": [
            {"term": t} for t in ("Stagiaire ai Engineer", "Systèmes Intelligents", "Llm", "Python")
        ],
    }
    assert [k["term"] for k in expected_keywords(offer)] == ["Llm", "Python"]
    assert past_title("Stage de fin d'études en Développement logiciel") == "Développement logiciel"
    assert past_title("Stage en Ingénierie des données") == "Ingénierie des données"
    assert past_title("Développeur back-end") == "Développeur back-end" and past_title(None) == ""


def test_a_remote_ollama_always_gets_the_same_context_size() -> None:
    import json

    import httpx

    from acip_ai.ollama_client import OllamaClient

    seen: list[dict] = []

    def answer(request: httpx.Request) -> httpx.Response:
        seen.append(json.loads(request.content))
        return httpx.Response(200, text=json.dumps({"message": {"content": "ok"}, "done": True}) + "\n")

    http = httpx.Client(transport=httpx.MockTransport(answer), base_url="http://vm")
    client = OllamaClient("http://vm", http, fixed_ctx=16_384, num_thread=15, keep_alive="24h")
    for asked in (8_192, 14_336, 20_480):
        client.chat("m", [], options={"num_ctx": asked})
    assert [b["options"]["num_ctx"] for b in seen] == [16_384, 16_384, 24_576]
    assert seen[0]["options"]["num_thread"] == 15 and seen[0]["keep_alive"] == "24h"
    OllamaClient("http://pc", http).chat("m", [], options={"num_ctx": 8_192})
    assert seen[-1]["options"] == {"num_ctx": 8_192} and seen[-1]["keep_alive"] == "10m"


def test_each_task_type_belongs_to_exactly_one_lane() -> None:
    from types import SimpleNamespace

    from acip_ai.pipelines import PIPELINES
    from acip_ai.worker import Worker

    settings = SimpleNamespace(acip_worker_id="w")
    lanes = {
        name: Worker(settings, None, None, PIPELINES, None, lane=name)
        for name in ("ai", "cv", "offers", "submit")
    }
    split = [t for name in ("cv", "offers", "submit") for t in lanes[name].types]
    assert sorted(split) == sorted(PIPELINES), "ni oubli, ni doublon"
    assert "offer.analyze" in lanes["offers"].types and "cv.generate" in lanes["cv"].types
    assert set(lanes["ai"].types) == set(lanes["cv"].types) | set(lanes["offers"].types)


def test_a_master_1_is_never_presented_as_a_full_master() -> None:
    first_year = {"education": [{"degree": "Master", "program": "Master 1 en Sécurité"}]}
    assert exact_master("titulaire d'un Master Sécurité", first_year) == "titulaire d'un Master 1 Sécurité"
    assert exact_master("un Master 1 en Sécurité", first_year) == "un Master 1 en Sécurité"
    full = {"education": [{"degree": "Master", "program": "Master Informatique"}]}
    assert exact_master("titulaire d'un Master", full) == "titulaire d'un Master"
