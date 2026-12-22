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
    aligned_title,
    assemble,
    ensure_keywords,
    real_missions,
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
from acip_ai.pipelines.ats import requirement_groups
from acip_ai.pipelines.match import check_conditions
from acip_ai.text import has_term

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
