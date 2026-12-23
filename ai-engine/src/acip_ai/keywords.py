"""Quels mots-clés d'une offre un candidat peut-il reprendre ? Règles déterministes, communes au CV et aux tests ATS.

Une offre mêle ce qu'elle attend du candidat (technologies, méthodes) et ce qui décrit l'employeur (sigles de ses
directions, noms de ses sites, son secteur). Seul le premier groupe a sa place dans un CV : recopier le second fait
monter un score, mais un recruteur y voit un CV rempli automatiquement.
"""

import re
from typing import Any

from .facts import _level
from .text import _fold, _unique, has_term

# « Bonne maîtrise de l'écosystème Linux » : le terme utile est « écosystème Linux ».
_QUALIFIER = re.compile(
    r"^(?:(?:très|bon(?:ne)?s?|solides?|excellentes?|fortes?|parfaites?)\s+)*"
    r"(?:ma[iî]trise|connaissances?|compétences?|notions?|expertises?|pratique|familiarité|niveau|intérêt)\s+"
    r"(?:(?:du|de|des|en|avec|sur|pour)\s+|d['’]\s*)(?:(?:les?|la|langages?|outils?|programmation)\s+|l['’]\s*)*",
    re.IGNORECASE,
)
_LEVEL_SUFFIX = re.compile(
    r"\s*:\s*(?:niveau\s+\w+|impérati\w+|obligatoire|souhaité\w*|requis\w*|exigé\w*)\s*$|\s+à\s+un\s+niveau\s+\w+\s*$",
    re.IGNORECASE,
)
_VERB_PHRASE = re.compile(
    r"^\w+(?:er|ir|re)\s+(?:des|les|la|le|du|de|un|une|en|aux|au|avec|sur)\b|^\w+(?:er|ir|re)\s+l['’]",
    re.IGNORECASE,
)
_NOT_A_SKILL = re.compile(
    r"^(?:capacité|aptitude|savoir|être|avoir|expérience\s+(?:de|dans|en)|première\s+expérience|formation|choix|création|mise\s+en|"
    r"établissement|ajout)\b",
    re.IGNORECASE,
)
MAX_WORDS = 5
MAX_CHARS = 45


def clean_term(term: str) -> str:
    """Le terme utile, sans la formule de niveau qui l'entoure."""
    return _LEVEL_SUFFIX.sub("", _QUALIFIER.sub("", term.strip())).strip(" .,;:")


def is_phrase(term: str) -> bool:
    """Vrai pour un morceau de phrase (« Capacité à diagnostiquer… ») : ce n'est pas une compétence citable."""
    words = re.findall(r"[^\s,;/]+", term)
    return (
        len(words) > MAX_WORDS
        or len(term) > MAX_CHARS
        or bool(_NOT_A_SKILL.match(term) or _VERB_PHRASE.match(term))
    )


def _asked_texts(analysis: dict[str, Any]) -> list[str]:
    return [r.get("text") or "" for r in analysis.get("requirements") or []] + list(
        analysis.get("missions") or []
    )


def employer_terms(terms: list[str], analysis: dict[str, Any]) -> list[str]:
    """Vocabulaire de l'employeur désigné par l'analyse, sauf ce qu'une exigence ou une mission cite vraiment."""
    asked = _asked_texts(analysis)
    return [t for t in _unique(terms) if not any(has_term(a, t) for a in asked)]


def is_title_fragment(term: str, analysis: dict[str, Any]) -> bool:
    """« Stagiaire AI Engineer », « Systèmes Intelligents » : un morceau de l'intitulé n'est pas une compétence, sauf
    si une exigence ou une mission le demande."""
    if re.match(r"(?:stagiaire|stage|alternan\w+|apprenti\w*)\b", term, re.IGNORECASE):
        return True
    in_title = " " in term and has_term(analysis.get("title") or "", term)
    return in_title and not any(has_term(t, term) for t in _asked_texts(analysis))


def expected_keywords(analysis: dict[str, Any]) -> list[dict[str, Any]]:
    """Mots-clés attendus du candidat : termes nettoyés, sans phrase ni vocabulaire de l'employeur."""
    employer = {_fold(t) for t in analysis.get("employerTerms") or []}
    # « M2 », « mathématiques appliquées » : la formation demandée se compare au diplôme réel, elle ne s'ajoute pas.
    asked = analysis.get("requirements") or []
    degree = [r.get("text") or "" for r in asked if r.get("category") == "DIPLOME"]
    other = [r.get("text") or "" for r in asked if r.get("category") != "DIPLOME"] + list(
        analysis.get("missions") or []
    )
    seen: dict[str, dict[str, Any]] = {}
    for k in analysis.get("keywords") or []:
        term = clean_term(k["term"])
        if not term or is_phrase(term) or _fold(term) in employer or _fold(k["term"]) in employer:
            continue  # une phrase se juge par le sens (T3), pas mot pour mot
        if is_title_fragment(term, analysis):
            continue
        if any(has_term(d, term) for d in degree) and not any(has_term(o, term) for o in other):
            continue
        known = seen.get(_fold(term))
        if known:
            known["weight"] = max(known["weight"], k.get("weight", 1))
            known["mandatory"] = known["mandatory"] or bool(k.get("mandatory"))
        else:
            seen[_fold(term)] = {
                "term": term,
                "weight": k.get("weight", 1),
                "mandatory": bool(k.get("mandatory")),
            }
    return list(seen.values())


def is_claimable_skill(term: str, analysis: dict[str, Any]) -> bool:
    """Le code peut-il ajouter lui-même ce terme aux compétences ? Oui si une exigence technique le nomme."""
    if is_phrase(term) or _level(term) is not None or re.search(r"\d\s*ans\b", term):
        return False
    return any(
        has_term(r.get("text") or "", term)
        for r in analysis.get("requirements") or []
        if r.get("category") in ("TECHNIQUE", "EXPERIENCE")
    )


# « apprentissage profond » et « apprentissage automatique » sont des techniques d'IA, pas des contrats.
_ALTERNANCE = re.compile(
    r"\balternan(?:ce|te?)s?\b|\bapprentie?s?\b|\bcontrats?\s+(?:d['’]\s*apprentissage|de\s+professionnalisation)\b|"
    r"\ben\s+apprentissage\b(?!\s+(?:profond|automatique|machine|supervisé|par))",
    re.IGNORECASE,
)
_CONTRACT_IN_TEXT = {
    "ALTERNANCE": _ALTERNANCE,
    "STAGE": re.compile(r"\b(?:stage|stagiaire)s?\b", re.IGNORECASE),
    "CDI": re.compile(r"\bCDI\b"),
    "CDD": re.compile(r"\bCDD\b"),
}
HEAD_CHARS = 300


def contract_from_text(text: str) -> str | None:
    """Type de contrat quand l'offre n'en cite qu'un seul ; sinon rien n'est affirmé.

    Stage et alternance ne comptent qu'en tête d'annonce : plus bas, l'entreprise présente souvent ses autres
    recrutements (« nous accueillons aussi des alternants »)."""
    found = [name for name, pattern in _CONTRACT_IN_TEXT.items() if pattern.search(text)]
    if len(found) != 1:
        return None
    if found[0] in ("STAGE", "ALTERNANCE") and not _CONTRACT_IN_TEXT[found[0]].search(text[:HEAD_CHARS]):
        return None
    return found[0]


def offer_contract(analysis: dict[str, Any]) -> str | None:
    """ALTERNANCE, STAGE, CDI, CDD, FREELANCE, ou None si l'offre ne le dit pas."""
    contract = analysis.get("contractType")
    return contract if contract and contract != "AUTRE" else contract_from_text(analysis.get("title") or "")


CONTRACT_LABEL = {
    "ALTERNANCE": "alternance",
    "STAGE": "stage",
    "CDI": "emploi en CDI",
    "CDD": "emploi en CDD",
    "FREELANCE": "mission en freelance",
}


def wrong_contract(text: str, contract: str | None) -> bool:
    """Le texte parle d'alternance alors que l'offre est un stage ou un emploi."""
    return contract not in (None, "ALTERNANCE") and bool(_ALTERNANCE.search(text))


def without_alternance(title: str) -> str:
    return re.sub(
        r"\s*(?:[,|:(-]\s*)?(?:en\s+)?(?:alternance|apprentissage(?!\s+(?:profond|automatique)))\)?",
        "",
        title,
        flags=re.IGNORECASE,
    ).strip(" ,-|:")


SENIORITY = re.compile(
    r"\b(?:confirm[ée]e?s?|s[ée]niors?|aguerrie?s?)\b|\b\d+\s*(?:ans|années)\s+d['’]expérience\b",
    re.IGNORECASE,
)
_SENIOR_TITLE = re.compile(
    r"\b((?:ingénieure?|développeu(?:r|se)|administrat(?:eur|rice)|technicienn?e?|consultante?|analyste|architecte|"
    r"expert|engineer|scientist|profil|professionnel(?:le)?)(?:\s+[^\s,.;:]+){0,3}?)\s+"
    r"(?:confirm[ée]e?|s[ée]nior|expériment[ée]e?|aguerrie?)\b",
    re.IGNORECASE,
)


def without_seniority(text: str) -> str:
    """« Ingénieur confirmé en IA » → « Ingénieur en IA » : un étudiant ne se présente pas comme confirmé."""
    return _SENIOR_TITLE.sub(r"\1", text)


def is_student(education: list[dict[str, Any]] | None, today: str) -> bool:
    """Une formation est en cours : date de fin à venir, ou marquée « en cours ». `today` au format AAAA-MM."""
    return any(e.get("current") or (e.get("endDate") or "") > today for e in education or [])


def cv_plain(cv: dict[str, Any]) -> str:
    """Tout le texte du CV où un mot-clé peut figurer."""
    parts = [cv.get("title"), cv.get("summary")]
    for e in cv.get("experiences") or []:
        parts += [e.get("title"), *(e.get("bullets") or [])]
    for p in cv.get("projects") or []:
        parts += [p.get("name"), *(p.get("bullets") or [])]
    for g in cv.get("skills") or []:
        parts += [g.get("category"), *(g.get("items") or [])]
    return "\n".join(p for p in parts if p)


def offer_sentences(analysis: dict[str, Any]) -> list[str]:
    """Les phrases de l'offre qu'un CV ne doit pas recopier (l'intitulé du poste, lui, peut être repris)."""
    return [
        *(analysis.get("missions") or []),
        *(r.get("text") or "" for r in analysis.get("requirements") or []),
        analysis.get("profileSummary") or "",
    ]
