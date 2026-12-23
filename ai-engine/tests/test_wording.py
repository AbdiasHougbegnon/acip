"""L'accroche et la lettre ne disent jamais mieux que le profil : diplôme en cours, langue, superlatif, genre."""

import copy

import pytest
from test_ats import ANALYSIS, CV
from test_cv_generation import FULL_PROFILE

from acip_ai.crews.cover_letter import LetterText, assemble_letter
from acip_ai.crews.cv_generation import (
    WRITE_DESCRIPTION,
    _refresh_checks,
    _with_rules,
    drop_repeated_bullets,
    ensure_skills,
)
from acip_ai.pipelines.ats import t4_technical
from acip_ai.text import clean_offer_title
from acip_ai.wording import exact_wording, studies_engineering, without_joined_skills

STUDENT = {
    "education": [
        {"degree": "Ingénieur", "program": "Cycle Ingénieur Systèmes", "current": True, "endDate": "2099-12"}
    ],
    "languages": [{"name": "Français", "level": "Bilingue"}, {"name": "Anglais", "level": "B2"}],
}


@pytest.mark.parametrize(
    ("before", "after"),
    [
        (
            "Ingénieur en Systèmes spécialisé en réseaux.",
            "Élève ingénieur en Systèmes spécialisé en réseaux.",
        ),
        ("Ingénieur diplômé d'une école d'ingénieurs, je code.", "Élève ingénieur en formation, je code."),
        (
            "Je suis rigoureux(se) et discret(e), conscient(e) d'évoluer ici.",
            "Je suis de nature rigoureuse et de nature discrète, en ayant conscience d'évoluer ici.",
        ),
        ("Je suis ingénieur, curieux.", "Je suis élève ingénieur, curieux."),
        ("Mon profil d'ingénieur en réseaux.", "Mon profil d'élève ingénieur en réseaux."),
        (
            "Rigoureux(se), bilingue en anglais et expert Word et Excel, je veux apprendre.",
            "De nature rigoureuse, avec un niveau B2 en anglais et à l'aise avec Word et Excel, je veux apprendre.",
        ),
        ("Bilingue français/anglais.", "Français et anglais (niveau B2)."),
        (
            "De nature rigoureuse et bilingue, je veux apprendre.",
            "De nature rigoureuse, avec un niveau B2 en anglais, je veux apprendre.",
        ),
        ("Bilingue, je lis la documentation.", "Avec un niveau B2 en anglais, je lis la documentation."),
        ("Je postule au poste d'Assistant(e) Veille.", "Je postule au poste d'Assistant Veille."),
        ("Je parle anglais courant.", "Je parle anglais (niveau B2)."),
        ("Je suis motivé(e) par la sécurité.", "J'ai une forte motivation pour la sécurité."),
        ("Expert en cybersécurité.", "À l'aise en cybersécurité."),
        ("Je suis expert du cloud.", "Je suis à l'aise avec le cloud."),
    ],
)
def test_claims_are_brought_back_to_the_profile(before: str, after: str) -> None:
    assert exact_wording(before, STUDENT) == after


@pytest.mark.parametrize(
    "text",
    [
        "Élève ingénieur en Systèmes d'Information.",
        "Je souhaite vous rejoindre en tant qu'ingénieur réseaux.",
        "J'ai travaillé avec un expert Word et une équipe d'experts en sécurité.",
        "Bilingue en français.",
        "Lecture de documentation en anglais.",
    ],
)
def test_true_or_unrelated_sentences_are_left_alone(text: str) -> None:
    assert exact_wording(text, STUDENT) == text


def test_a_graduate_engineer_and_a_fluent_speaker_keep_their_words() -> None:
    graduate = {
        "education": [{"degree": "Ingénieur", "program": "Génie logiciel", "current": False}],
        "languages": [{"name": "Anglais", "level": "C1"}],
    }
    assert not studies_engineering(graduate)
    assert exact_wording("Ingénieur en réseaux, bilingue en anglais.", graduate) == (
        "Ingénieur en réseaux, bilingue en anglais."
    )


def test_the_summary_and_the_letter_are_corrected_and_the_agents_are_told() -> None:
    profile = {**copy.deepcopy(FULL_PROFILE), **STUDENT}
    cv = copy.deepcopy(CV)
    cv["summary"] = "Ingénieur en Systèmes, rigoureux(se) et bilingue en anglais."
    _refresh_checks(cv, profile, ANALYSIS)
    assert (
        cv["summary"] == "Élève ingénieur en Systèmes, de nature rigoureuse et avec un niveau B2 en anglais."
    )
    letter = assemble_letter(
        profile, ANALYSIS, cv, LetterText(paragraphs=["Expert en réseaux, je suis bilingue en anglais."])
    )
    assert letter["body"] == "À l'aise en réseaux, j'ai un niveau B2 en anglais."
    prompt = _with_rules(WRITE_DESCRIPTION, profile, ANALYSIS)
    assert "élève ingénieur" in prompt and "Anglais B2" in prompt and "double genre" in prompt


def test_an_unknown_double_gender_form_is_reported() -> None:
    cv = copy.deepcopy(CV)
    cv["summary"] = "Candidat(e) avec le goût du terrain."
    _refresh_checks(cv, {**copy.deepcopy(FULL_PROFILE), **STUDENT}, ANALYSIS)
    assert any("double genre" in c["message"] for c in cv["checks"])
    letter = assemble_letter(
        FULL_PROFILE, ANALYSIS, cv, LetterText(paragraphs=["Je suis prêt(e) à apprendre."])
    )
    assert any("double genre" in c["message"] for c in letter["checks"])


def test_a_joined_skill_is_not_listed_twice() -> None:
    assert without_joined_skills(["Word et Excel", "TCP/IP"], {"word", "excel"}) == ["TCP/IP"]


def test_the_job_title_has_no_double_gender_and_joined_skills_are_not_repeated() -> None:
    assert (
        clean_offer_title("Assistant(e) Veille et Cybersécurité H/F") == "Assistant Veille et Cybersécurité"
    )
    cv = {"skills": [{"category": "Outils", "items": ["Word", "Excel"]}], "added": []}
    report = {"correctable": [{"section": "skills", "terms": ["Word et Excel", "Python"]}]}
    ensure_skills(cv, report)
    assert cv["skills"][-1]["items"] == ["Python"]


def test_two_tools_named_together_count_when_each_is_in_the_cv() -> None:
    requirement = {"text": "Word et Excel", "category": "TECHNIQUE", "mandatory": True, "importance": 4}
    keywords = [{"term": "Word et Excel", "weight": 8, "mandatory": True}]
    cv = {
        "skills": [{"category": "Outils", "items": ["Word", "Excel"]}],
        "experiences": [{"bullets": ["Rédaction de notes sous Word.", "Suivi des alertes dans Excel."]}],
    }
    assert t4_technical([requirement], keywords, cv)["passed"]
    cv["experiences"][0]["bullets"].pop()
    assert not t4_technical([requirement], keywords, cv)["passed"]


@pytest.mark.parametrize(
    ("offer", "title"),
    [
        (
            "Stage de fin d'étude ingénieur - traitement de données numériques (DSI/TSI) H/F",
            "Traitement de données numériques",
        ),
        (
            "Stage - Assistant Cybersécurité & Sécurité Économique H/F",
            "Assistant Cybersécurité & Sécurité Économique",
        ),
        ("Stage Pfe- Dev Full Stack GO Next.Js & IA H/F", "Dev Full Stack GO Next.Js & IA"),
        ("[STAGE] - DATA Engineer H/F", "DATA Engineer"),
        ("Alternance Administrateur Systèmes - Paris H/F", "Administrateur Systèmes"),
        ("Data Scientist - Stage H/F", "Data Scientist"),
    ],
)
def test_the_contract_is_not_the_job_title(offer: str, title: str) -> None:
    assert clean_offer_title(offer) == title


def test_a_mission_is_written_once() -> None:
    chain = (
        "Développement d'une chaîne de conversion contrôlée pour l'interopérabilité des données entre formats"
    )
    cv = {
        "experiences": [
            {
                "bullets": [
                    chain + ".",
                    chain + " en informatique.",
                    "Journal des anomalies suivi chaque semaine.",
                ]
            },
            {
                "bullets": [
                    chain + ".",
                    "Rédaction de recommandations pour les équipes techniques.",
                    "Tests automatisés.",
                ]
            },
        ],
        "added": [{"kind": "MISSION", "text": chain + ".", "where": "A"}],
    }
    drop_repeated_bullets(cv)
    bullets = [b for e in cv["experiences"] for b in e["bullets"]]
    assert [b for b in bullets if b.startswith("Développement")] == [chain + " en informatique."]
    assert [len(e["bullets"]) for e in cv["experiences"]] == [2, 2]


def test_a_level_is_not_a_skill() -> None:
    assert without_joined_skills(["Python", "C++", "Bases en Python ou C++"], set()) == ["Python", "C++"]
    assert exact_wording(
        "Élève ingénieur en Cycle Ingénieur Réseaux, mon expertise en Bases en Python.", STUDENT
    ) == ("Élève ingénieur en Réseaux, mes bases en Python.")
