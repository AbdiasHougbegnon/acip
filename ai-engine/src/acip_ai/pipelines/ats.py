"""ats.evaluate : les 10 tests ATS, calculés par le code sur le CV réellement rendu (PDF et DOCX).

Aucun score ne vient d'un modèle. Les embeddings (proximité de sens) servent aux tests T3, T5 et T8 ; tout le reste
est lexical ou structurel. Chaque test donne un score sur 100, un seuil, un verdict et des échecs détaillés ; un échec
est « corrigeable » si l'optimiseur peut le résoudre sans toucher aux faits verrouillés (diplôme, conditions, gabarit).

Ces tests simulent des comportements courants des logiciels de recrutement ; ils ne reproduisent pas un ATS précis
et ne garantissent pas qu'un vrai ATS retiendra le CV.
"""

import json
import math
import re
from datetime import UTC, datetime
from typing import Any

from ..contracts import LeasedTask
from ..crews.job_intelligence import GENERIC_TERMS
from ..facts import _level
from ..llm import Outcome, PipelineError, TaskContext, run_metadata
from ..text import _fold, clean_offer_title

TASK_TYPE = "ats.evaluate"
PROMPT_VERSION = "ats.v1"
ROLE = "embeddings"
THRESHOLD = 75
SEMANTIC = 0.50
SECTIONS = ("EXPÉRIENCE PROFESSIONNELLE", "FORMATION", "COMPÉTENCES")
NAMES = {
    "T1": "Extraction des informations du CV",
    "T2": "Correspondance des mots-clés",
    "T3": "Correspondance sémantique",
    "T4": "Compétences techniques",
    "T5": "Expériences professionnelles",
    "T6": "Qualifications et formations",
    "T7": "Compatibilité du format",
    "T8": "Pertinence globale du CV",
    "T9": "Cohérence CV et lettre de motivation",
    "T10": "Critères spécifiques de l'offre",
}


def run(task: LeasedTask, ctx: TaskContext) -> Outcome:
    started = datetime.now(UTC)
    cv, analysis = task.payload.get("cv"), task.payload.get("analysis")
    match, rendered = task.payload.get("match") or {}, task.payload.get("rendered") or {}
    if not isinstance(cv, dict) or not isinstance(analysis, dict):
        raise PipelineError("CV ou analyse d'offre manquant", retryable=False)
    route = ctx.route(ROLE)
    passages = cv_passages(cv)
    requirements = [r["text"] for r in analysis.get("requirements") or []]
    missions = list(analysis.get("missions") or [])
    vectors: list[list[float]] = []
    if passages and (requirements or missions):
        ctx.guard.check(route.model)
        vectors = ctx.ollama.embed(
            route.model, requirements + missions + [p["text"] for p in passages]
        ).vectors
        ctx.guard.note_loaded()
    report = evaluate(
        cv,
        analysis,
        match,
        rendered,
        passages,
        vectors,
        letter=task.payload.get("letter") or cv.get("letter"),
    )
    return Outcome(result={"report": report}, run=run_metadata(started, None, PROMPT_VERSION, route.model))


def cv_passages(cv: dict[str, Any]) -> list[dict[str, Any]]:
    """Les passages du CV qu'un recruteur (ou un ATS) lit : accroche, réalisations, projets, groupes de compétences."""
    out = [{"section": "summary", "id": None, "text": cv.get("summary") or ""}]
    for e in cv.get("experiences") or []:
        out += [{"section": "experiences", "id": e.get("id"), "text": b} for b in e.get("bullets") or []]
    for p in cv.get("projects") or []:
        out += [{"section": "projects", "id": p.get("id"), "text": b} for b in p.get("bullets") or []]
    for g in cv.get("skills") or []:
        out.append(
            {
                "section": "skills",
                "id": g.get("category"),
                "text": f"{g.get('category')} : {', '.join(g.get('items') or [])}",
            }
        )
    return [p for p in out if p["text"].strip()]


def evaluate(
    cv: dict[str, Any],
    analysis: dict[str, Any],
    match: dict[str, Any],
    rendered: dict[str, Any],
    passages: list[dict[str, Any]],
    vectors: list[list[float]],
    letter: dict[str, Any] | None = None,
) -> dict[str, Any]:
    requirements = analysis.get("requirements") or []
    missions = analysis.get("missions") or []
    n_req, n_mis = len(requirements), len(missions)
    req_vec, mis_vec, pas_vec = vectors[:n_req], vectors[n_req : n_req + n_mis], vectors[n_req + n_mis :]
    cv_text = _fold(
        json.dumps(
            {k: cv.get(k) for k in ("title", "summary", "experiences", "projects", "skills")},
            ensure_ascii=False,
        )
    )
    tests = [
        t1_extraction(cv, rendered),
        t2_keywords(analysis, cv_text, _cv_level(cv)),
        t3_semantic(requirements, req_vec, passages, pas_vec),
        t4_technical(requirements, analysis.get("keywords") or [], cv),
        t5_experience(missions, mis_vec, passages, pas_vec, analysis.get("keywords") or []),
        t6_education(requirements, cv),
        t7_format(rendered),
    ]
    tests.append(t8_relevance(tests, passages, pas_vec, req_vec, analysis.get("keywords") or []))
    tests.append(t9_letter(cv, analysis, letter))
    tests.append(t10_criteria(match))
    applicable = [t for t in tests if t["applicable"]]
    return {
        "tests": tests,
        "passed": sum(t["passed"] for t in applicable),
        "applicable": len(applicable),
        "score": round(sum(t["score"] for t in applicable) / len(applicable)) if applicable else None,
        "correctable": [f for t in applicable if not t["passed"] for f in t["failures"] if f["correctable"]],
        "threshold": THRESHOLD,
        "disclaimer": "Simulation de comportements ATS courants : ne garantit pas le résultat d'un ATS réel.",
    }


def _test(
    test_id: str,
    score: float,
    details: str,
    failures: list[dict[str, Any]],
    applicable: bool = True,
    threshold: int = THRESHOLD,
) -> dict[str, Any]:
    score = max(0, min(100, round(score)))
    return {
        "id": test_id,
        "name": NAMES[test_id],
        "score": score,
        "threshold": threshold,
        "passed": applicable and score >= threshold,
        "applicable": applicable,
        "details": details,
        "failures": failures if applicable else [],
    }


def _failure(
    reason: str, correctable: bool, hint: str, section: str | None = None, terms: list[str] | None = None
):
    return {
        "reason": reason,
        "correctable": correctable,
        "hint": hint,
        "section": section,
        "terms": terms or [],
    }


def t1_extraction(cv: dict[str, Any], rendered: dict[str, Any]) -> dict[str, Any]:
    """Un ATS relit le fichier : nom, contact, sections, entreprises et dates doivent ressortir du texte extrait."""
    header = cv.get("header") or {}
    expected = [
        ("nom", f"{header.get('firstName') or ''} {header.get('lastName') or ''}".strip()),
        ("e-mail", header.get("email")),
        ("téléphone", header.get("phone")),
    ]
    expected += [(f"section {s.lower()}", s) for s in SECTIONS]
    for e in cv.get("experiences") or []:
        expected.append((f"entreprise {e.get('company')}", e.get("company")))
    expected = [(label, value) for label, value in expected if value]
    failures, found = [], 0
    for fmt in ("pdf", "docx"):
        text = _fold(rendered.get(f"{fmt}Text") or "")
        for label, value in expected:
            if _fold(value) in text:
                found += 1
            else:
                failures.append(
                    _failure(
                        f"{label} introuvable dans le texte extrait du {fmt.upper()}",
                        False,
                        "Vérifier le gabarit de rendu.",
                    )
                )
    total = 2 * len(expected)
    return _test(
        "T1",
        100 * found / total if total else 0,
        f"{found}/{total} éléments retrouvés dans le PDF et le DOCX",
        failures,
    )


def t2_keywords(analysis: dict[str, Any], cv_text: str, cv_level: int | None = None) -> dict[str, Any]:
    # Un niveau de diplôme (« Bac +3 ») est couvert si le CV affiche ce niveau ou plus ; un terme générique
    # (« Alternance ») ne distingue aucun candidat : il ne compte pas.
    keywords = [
        k
        for k in analysis.get("keywords") or []
        if _fold(k["term"]) not in GENERIC_TERMS
        and not (_level(k["term"]) is not None and cv_level is not None and cv_level >= _level(k["term"]))
    ]
    total = sum(k["weight"] for k in keywords)
    if not total:
        return _test("T2", 100, "Aucun mot-clé pondéré dans l'offre", [])
    missing = [k for k in keywords if _fold(k["term"]) not in cv_text]
    score = 100 * (total - sum(k["weight"] for k in missing)) / total
    missing_mandatory = [k["term"] for k in missing if k.get("mandatory")]
    if missing_mandatory:
        score = min(score, 60)
    failures = []
    fixable = [k["term"] for k in missing if _level(k["term"]) is None]
    if fixable:
        failures.append(
            _failure(
                "Mots-clés de l'offre absents du CV",
                True,
                "Intégrer ces termes exacts là où ils décrivent ce que le candidat a fait ou sait faire.",
                "experiences",
                sorted(fixable, key=lambda t: -next(k["weight"] for k in keywords if k["term"] == t))[:12],
            )
        )
    if any(_level(t) is not None for t in missing_mandatory):
        failures.append(
            _failure(
                "Niveau de diplôme demandé absent", False, "Fait verrouillé : non corrigeable par le CV."
            )
        )
    detail = f"{round(score)} % du poids des mots-clés présent ; {len(missing)} absents dont {len(missing_mandatory)} obligatoires"
    return _test("T2", score, detail, failures)


def _cv_level(cv: dict[str, Any]) -> int | None:
    levels = [
        lv
        for e in cv.get("education") or []
        for lv in [
            _level(" ".join(str(x) for x in (e.get("degreeLevel"), e.get("degree"), e.get("program")) if x))
        ]
        if lv
    ]
    return max(levels, default=None)


def t3_semantic(requirements, req_vec, passages, pas_vec) -> dict[str, Any]:
    if not requirements or not pas_vec:
        return _test(
            "T3",
            100 if not requirements else 0,
            "Pas d'exigence à comparer" if not requirements else "Aucun passage",
            [],
        )
    total = covered = 0.0
    uncovered = []
    for r, rv in zip(requirements, req_vec, strict=False):
        weight = r.get("importance", 1) * (2 if r.get("mandatory") else 1)
        total += weight
        best = max(_cos(rv, pv) for pv in pas_vec)
        if best >= SEMANTIC:
            covered += weight
        elif r.get("category") not in ("DIPLOME",):
            uncovered.append(r["text"])
    failures = (
        [
            _failure(
                "Exigences sans passage proche dans le CV",
                True,
                "Ajouter une réalisation ou une phrase d'accroche qui répond à chacune.",
                "experiences",
                uncovered[:8],
            )
        ]
        if uncovered
        else []
    )
    return _test(
        "T3",
        100 * covered / total if total else 100,
        f"{len(requirements) - len(uncovered)}/{len(requirements)} exigences couvertes par le sens",
        failures,
    )


def requirement_groups(requirement: dict[str, Any], keywords: list[dict[str, Any]]) -> list[list[str]]:
    """Termes d'une exigence technique, en groupes : « PowerShell, Python ou Bash » = un groupe, un seul suffit."""
    text = requirement["text"]
    terms = [k["term"] for k in keywords if _fold(k["term"]) in _fold(text)] or [text]
    if re.search(r"\b(ou|or)\b", text.lower()):
        return [terms]
    return [[t] for t in terms]


def t4_technical(requirements, keywords, cv) -> dict[str, Any]:
    tech = [r for r in requirements if r.get("category") == "TECHNIQUE"]
    if not tech:
        return _test("T4", 100, "Aucune exigence technique", [])
    skills_text = _fold(" ".join(i for g in cv.get("skills") or [] for i in g.get("items") or []))
    bullets_text = _fold(
        " ".join(
            b
            for e in [*(cv.get("experiences") or []), *(cv.get("projects") or [])]
            for b in e.get("bullets") or []
        )
    )

    def present(term: str) -> bool:
        return _fold(term) in skills_text and _fold(term) in bullets_text

    shares, missing = [], []
    for r in tech:
        groups = requirement_groups(r, keywords)
        met = [g for g in groups if any(present(t) for t in g)]
        shares.append(len(met) / len(groups))
        missing += [t for g in groups if g not in met for t in g]
    full = sum(1 for x in shares if x == 1)
    failures = (
        [
            _failure(
                "Compétences techniques absentes de la section Compétences ou d'une réalisation",
                True,
                "Chaque technologie demandée doit figurer dans Compétences et dans au moins une réalisation.",
                "skills",
                list(dict.fromkeys(missing))[:12],
            )
        ]
        if missing
        else []
    )
    return _test(
        "T4",
        100 * sum(shares) / len(tech),
        f"{full}/{len(tech)} exigences techniques entièrement présentes dans Compétences et dans une réalisation",
        failures,
    )


MAIN_MISSIONS = (
    8  # les offres listent leurs missions principales en premier ; un CV d'alternant n'en couvre pas 18
)


def t5_experience(missions, mis_vec, passages, pas_vec, keywords) -> dict[str, Any]:
    missions, mis_vec = missions[:MAIN_MISSIONS], mis_vec[:MAIN_MISSIONS]
    if not missions:
        return _test("T5", 100, "Aucune mission décrite dans l'offre", [])
    bullets = [
        (p, v) for p, v in zip(passages, pas_vec, strict=False) if p["section"] in ("experiences", "projects")
    ]
    covered, uncovered = 0, []
    for m, mv in zip(missions, mis_vec, strict=False):
        terms = [k["term"] for k in keywords if _fold(k["term"]) in _fold(m)]
        lexical = (
            any(all(_fold(x) in _fold(p["text"]) for x in terms) for p, _ in bullets) if terms else False
        )
        semantic = any(_cos(mv, v) >= SEMANTIC for _, v in bullets) if mis_vec else False
        if lexical or semantic:
            covered += 1
        else:
            uncovered.append(m)
    failures = (
        [
            _failure(
                "Missions de l'offre sans réalisation correspondante",
                True,
                "Reformuler une réalisation existante pour qu'elle réponde à la mission.",
                "experiences",
                uncovered[:8],
            )
        ]
        if uncovered
        else []
    )
    return _test(
        "T5",
        100 * covered / len(missions),
        f"{covered}/{len(missions)} missions principales couvertes par une réalisation",
        failures,
    )


def t6_education(requirements, cv) -> dict[str, Any]:
    diploma = [r for r in requirements if r.get("category") == "DIPLOME" and _level(r["text"]) is not None]
    if not diploma:
        return _test("T6", 100, "Aucun niveau de diplôme exigé", [])
    levels = [
        lv
        for e in cv.get("education") or []
        for lv in [
            _level(" ".join(str(x) for x in (e.get("degreeLevel"), e.get("degree"), e.get("program")) if x))
        ]
        if lv
    ]
    best = max(levels, default=None)
    ok = [r for r in diploma if best is not None and best >= _level(r["text"])]
    failures = (
        []
        if len(ok) == len(diploma)
        else [
            _failure(
                "Niveau de diplôme inférieur à la demande",
                False,
                "Fait verrouillé : non corrigeable par le CV.",
            )
        ]
    )
    return _test(
        "T6",
        100 * len(ok) / len(diploma),
        f"Niveau le plus haut du CV : Bac+{best}" if best else "Aucun niveau dans le CV",
        failures,
    )


def t7_format(rendered: dict[str, Any]) -> dict[str, Any]:
    checks, failures = [], []
    pages = rendered.get("pdfPages") or 0
    checks.append(pages == 1)
    if pages != 1:
        failures.append(
            _failure(
                f"Le CV fait {pages} pages",
                True,
                "Réduire à une page : 3 réalisations au plus par expérience, phrases plus courtes.",
                "length",
            )
        )
    headings = [s in (rendered.get("pdfText") or "") for s in SECTIONS]
    checks.append(all(headings))
    if not all(headings):
        failures.append(_failure("Titres de section standard manquants", False, "Vérifier le gabarit."))
    checks.append(not rendered.get("docxHeaderFooterChars"))
    checks.append(not rendered.get("docxTables"))
    checks.append(len(rendered.get("pdfText") or "") > 400)
    if rendered.get("docxHeaderFooterChars") or rendered.get("docxTables"):
        failures.append(
            _failure("En-tête, pied de page ou tableau dans le DOCX", False, "Vérifier le gabarit.")
        )
    score = 100 * sum(checks) / len(checks)
    if pages != 1:
        score = min(score, 60)  # un CV d'alternant tient sur une page : au-delà, le test échoue
    return _test(
        "T7", score, f"{pages} page(s), {sum(checks)}/{len(checks)} contrôles de format réussis", failures
    )


def t8_relevance(tests, passages, pas_vec, req_vec, keywords) -> dict[str, Any]:
    core = [t["score"] for t in tests if t["id"] in ("T2", "T3", "T4", "T5", "T6")]
    composite = sum(core) / len(core) if core else 0
    bullets = [
        (p, v) for p, v in zip(passages, pas_vec, strict=False) if p["section"] in ("experiences", "projects")
    ]
    folded_terms = [_fold(k["term"]) for k in keywords]
    relevant = sum(
        1
        for p, v in bullets
        if any(t in _fold(p["text"]) for t in folded_terms)
        or (req_vec and max(_cos(v, rv) for rv in req_vec) >= SEMANTIC)
    )
    share = 100 * relevant / len(bullets) if bullets else 0
    score = 0.7 * composite + 0.3 * share
    failures = (
        []
        if score >= THRESHOLD
        else [
            _failure(
                "CV trop peu centré sur l'offre",
                True,
                "Recentrer l'accroche et les réalisations sur les missions de l'offre.",
                "summary",
            )
        ]
    )
    return _test(
        "T8",
        score,
        f"Moyenne T2 à T6 : {round(composite)} ; {round(share)} % des réalisations liées à l'offre",
        failures,
    )


def t9_letter(cv, analysis, letter) -> dict[str, Any]:
    """Cohérence CV et lettre : entreprise, poste, mots-clés, aucune compétence absente du CV, longueur."""
    if not letter:
        return _test("T9", 0, "Lettre de motivation absente", [], applicable=False)
    from ..crews.cover_letter import letter_terms_outside_cv

    text = _fold(letter.get("body") or "")
    words = len((letter.get("body") or "").split())
    keywords = [k["term"] for k in analysis.get("keywords") or [] if _fold(k["term"]) not in GENERIC_TERMS]
    top = keywords[:10]
    in_letter = [k for k in top if _fold(k) in text]
    outside = letter_terms_outside_cv(letter, cv, keywords)
    company = analysis.get("company")
    title = clean_offer_title(analysis.get("title") or "")
    title_terms = [w for w in re.findall(r"\w+", title.lower()) if len(w) > 3]
    checks = {
        "company": not company or _fold(company) in text,
        "title": not title_terms or sum(_fold(w) in text for w in title_terms) * 2 >= len(title_terms),
        "keywords": len(in_letter) >= min(5, len(top)),
        "coherent": not outside,
        "length": 150 <= words <= 450,
        "style": not any("Superlatif" in (c.get("message") or "") for c in letter.get("checks") or []),
    }
    failures = []
    if not checks["company"]:
        failures.append(
            _failure(
                "La lettre ne cite pas l'entreprise",
                True,
                f"Citer {company} dès le premier paragraphe.",
                "letter",
            )
        )
    if not checks["title"]:
        failures.append(
            _failure(
                "La lettre ne reprend pas l'intitulé du poste", True, f"Citer l'intitulé : {title}.", "letter"
            )
        )
    if not checks["keywords"]:
        missing = [k for k in top if k not in in_letter]
        failures.append(
            _failure(
                "Mots-clés de l'offre absents de la lettre",
                True,
                "Les reprendre là où le CV les justifie.",
                "letter",
                missing[:6],
            )
        )
    if not checks["coherent"]:
        failures.append(
            _failure(
                "La lettre affirme des compétences absentes du CV",
                True,
                "Ne garder que ce que le CV affirme.",
                "letter",
                outside,
            )
        )
    if not checks["length"]:
        failures.append(
            _failure(
                f"Longueur de la lettre hors norme ({words} mots)",
                True,
                "Viser 250 à 400 mots (150 au minimum).",
                "letter",
            )
        )
    if not checks["style"]:
        failures.append(
            _failure(
                "Superlatifs dans la lettre",
                True,
                "Remplacer « parfaitement », « passionné », « expert »… par des faits.",
                "letter",
            )
        )
    score = 100 * sum(checks.values()) / len(checks)
    if not checks["company"] or not checks["coherent"]:
        score = min(score, 60)  # lettre générique ou incohérente avec le CV : échec, quel que soit le reste
    if not checks["style"]:
        score = min(score, 70)  # un recruteur lit la lettre : les superlatifs sont corrigés avant l'envoi
    return _test(
        "T9",
        score,
        f"{len(in_letter)}/{len(top)} mots-clés principaux, {words} mots, {len(outside)} compétence(s) hors CV",
        failures,
    )


def t10_criteria(match: dict[str, Any]) -> dict[str, Any]:
    conditions = match.get("conditions") or []
    blocking = match.get("blocking") or []
    known = [c for c in conditions if c.get("status") != "INCONNU"]
    value = {"OK": 1.0, "A_VERIFIER": 0.75, "INCOMPATIBLE": 0.0}
    score = 100 * sum(value.get(c["status"], 0) for c in known) / len(known) if known else 100
    if blocking:
        score = min(score, 40)
    failures = [
        _failure(f"Critère de l'offre non rempli : {b}", False, "Fait verrouillé (diplôme ou condition).")
        for b in blocking
    ]
    return _test(
        "T10", score, f"{len(known)} condition(s) comparée(s), {len(blocking)} bloquante(s)", failures
    )


def _cos(a: list[float], b: list[float]) -> float:
    dot = sum(x * y for x, y in zip(a, b, strict=False))
    norm = math.sqrt(sum(x * x for x in a) * sum(y * y for y in b))
    return dot / norm if norm else 0.0
