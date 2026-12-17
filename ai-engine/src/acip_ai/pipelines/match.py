"""match.compute : compare le profil du candidat aux exigences d'une offre et calcule les scores, par le code.

Aucun score n'est fixé par un modèle. Pour chaque exigence, le niveau de correspondance suit des règles explicites :

- EXACT    : tous les termes clés de l'exigence figurent dans le profil (compétences, technologies, missions…) ;
- PARTIEL  : une partie seulement de ces termes y figure ;
- INDIRECT : aucun terme commun, mais un passage du profil est proche par le sens (embeddings). Mesuré le
             17/12/2026 avec embeddinggemma : la proximité sépare le lié (≥ 0,50) du hors-sujet (≤ 0,40) mais pas une
             compétence de sa voisine (Bash/PowerShell 0,63 > Java/expérience Java 0,55). Elle ne vaut donc jamais
             preuve : au mieux une piste, de niveau INDIRECT ;
- ABSENT   : rien de tout cela ;
- INCONNU  : exigence qu'un profil ne peut pas prouver (savoir-être sans passage proche).

Le diplôme se compare par niveau (Bac+N). Seuls les faits verrouillés (diplôme, conditions) peuvent bloquer ; une
compétence absente est listée « à ajouter au CV », à confirmer par l'utilisateur. Les conditions de l'offre (contrat, rythme, date,
lieu) sont comparées aux préférences et signalées à part, jamais noyées dans un score.
"""

import math
import re
import unicodedata
from datetime import UTC, datetime
from typing import Any

from ..contracts import LeasedTask
from ..llm import Outcome, PipelineError, TaskContext, run_metadata
from ..text import _fold

TASK_TYPE = "match.compute"
PROMPT_VERSION = "match.v1"
ROLE = "embeddings"

SEMANTIC_THRESHOLD = 0.50
LEVEL_VALUE = {"EXACT": 1.0, "PARTIEL": 0.6, "INDIRECT": 0.25, "ABSENT": 0.0}
WEIGHTS = {"requirements": 0.6, "keywords": 0.3, "conditions": 0.1}


def run(task: LeasedTask, ctx: TaskContext) -> Outcome:
    started = datetime.now(UTC)
    profile = task.payload.get("profile")
    analysis = task.payload.get("analysis")
    if not isinstance(profile, dict) or not isinstance(analysis, dict):
        raise PipelineError("Profil ou analyse d'offre manquant", retryable=False)
    route = ctx.route(ROLE)
    evidence = profile_evidence(profile)
    requirements = analysis.get("requirements") or []
    to_embed = [r["text"] for r in requirements] + [e["text"] for e in evidence]
    vectors: list[list[float]] = []
    if requirements and evidence:
        ctx.guard.check(route.model)
        vectors = ctx.ollama.embed(route.model, to_embed).vectors
        ctx.guard.note_loaded()
    result = compute(profile, analysis, evidence, vectors)
    return Outcome(result=result, run=run_metadata(started, None, PROMPT_VERSION, route.model))


def profile_evidence(profile: dict[str, Any]) -> list[dict[str, Any]]:
    """Chaque fait du profil qui peut prouver une exigence, avec sa source (section, identifiant, libellé)."""
    out: list[dict[str, Any]] = []

    def add(section: str, item: dict[str, Any], label: str, *parts: Any) -> None:
        text = " ".join(str(p) for p in parts if p)
        if text.strip():
            out.append({"section": section, "id": item.get("id"), "label": label, "text": text})

    for s in profile.get("skills") or []:
        add("skills", s, s.get("name") or "", s.get("name"), s.get("category"))
    for e in profile.get("experiences") or []:
        label = " — ".join(x for x in (e.get("title"), e.get("company")) if x)
        add("experiences", e, label, e.get("title"), ", ".join(e.get("technologies") or []))
        for m in [*(e.get("missions") or []), *(e.get("achievements") or [])]:
            add("experiences", e, label, m)
    for p in profile.get("projects") or []:
        add(
            "projects",
            p,
            p.get("name") or "",
            p.get("name"),
            p.get("description"),
            ", ".join(p.get("technologies") or []),
        )
    for ed in profile.get("education") or []:
        label = " — ".join(x for x in (ed.get("degree") or ed.get("program"), ed.get("school")) if x)
        add(
            "education",
            ed,
            label,
            ed.get("degree"),
            ed.get("program"),
            ed.get("specialty"),
            ed.get("degreeLevel"),
        )
    for c in profile.get("certifications") or []:
        add("certifications", c, c.get("name") or "", c.get("name"), c.get("issuer"))
    for lang in profile.get("languages") or []:
        add("languages", lang, lang.get("name") or "", lang.get("name"), lang.get("level"))
    return out


def compute(
    profile: dict[str, Any],
    analysis: dict[str, Any],
    evidence: list[dict[str, Any]],
    vectors: list[list[float]],
) -> dict[str, Any]:
    requirements = analysis.get("requirements") or []
    keywords = analysis.get("keywords") or []
    corpus = " ".join(_fold(e["text"]) for e in evidence)
    req_vectors = vectors[: len(requirements)]
    ev_vectors = vectors[len(requirements) :]
    matrix = [
        match_requirement(
            r, keywords, evidence, corpus, profile, req_vectors[i] if req_vectors else None, ev_vectors
        )
        for i, r in enumerate(requirements)
    ]
    keyword_rows = [
        {
            "term": k["term"],
            "weight": k["weight"],
            "mandatory": k.get("mandatory", False),
            "found": _fold(k["term"]) in corpus,
        }
        for k in keywords
    ]
    conditions = check_conditions(profile, analysis)
    scores = score(matrix, keyword_rows, conditions)
    # Règle des faits (décidée le 17/12/2026) : seuls les faits verrouillés peuvent bloquer — niveau de diplôme
    # insuffisant, condition incompatible. Une compétence absente du profil reste libre : la rédaction pourra
    # l'ajouter, marquée « ajoutée au CV » et à confirmer, et elle passera en tête des prérequis à réviser.
    blocking = [m["requirement"] for m in matrix if m["category"] == "DIPLOME" and m["level"] == "ABSENT"]
    blocking += [c["label"] for c in conditions if c["status"] == "INCOMPATIBLE"]
    to_add = [
        m["requirement"]
        for m in matrix
        if m["level"] in ("ABSENT", "INDIRECT") and m["category"] not in ("DIPLOME", "COMPORTEMENTALE")
    ]
    return {
        "matrix": matrix,
        "keywords": keyword_rows,
        "conditions": conditions,
        "scores": scores,
        "blocking": blocking,
        "toAdd": to_add,
        "priority": priority(scores["fit"], blocking),
        "summary": summary(matrix, keyword_rows),
        "semanticThreshold": SEMANTIC_THRESHOLD,
    }


def match_requirement(
    req: dict[str, Any],
    keywords: list[dict[str, Any]],
    evidence: list[dict[str, Any]],
    corpus: str,
    profile: dict[str, Any],
    req_vector: list[float] | None,
    ev_vectors: list[list[float]],
) -> dict[str, Any]:
    row: dict[str, Any] = {
        "requirement": req["text"],
        "category": req.get("category"),
        "mandatory": bool(req.get("mandatory")),
        "importance": int(req.get("importance") or 1),
        "terms": [],
        "found": [],
        "evidence": [],
        "method": None,
        "level": "ABSENT",
    }
    if req.get("category") == "DIPLOME":
        level = degree_match(req["text"], profile)
        if level is not None:
            row.update(level)
            return row
    folded_req = _fold(req["text"])
    terms = [k["term"] for k in keywords if len(_fold(k["term"])) >= 2 and _fold(k["term"]) in folded_req]
    if not terms and len(folded_req) <= 40:
        terms = [req["text"]]
    found = [t for t in terms if _fold(t) in corpus]
    row["terms"], row["found"] = terms, found
    if terms and found:
        row["level"] = "EXACT" if len(found) == len(terms) else "PARTIEL"
        row["method"] = "termes"
        row["evidence"] = _sources(evidence, found)
        return row
    if req_vector is not None and ev_vectors:
        best_i, best = max(enumerate(_cosine(req_vector, v) for v in ev_vectors), key=lambda p: p[1])
        row["similarity"] = round(best, 3)
        if best >= SEMANTIC_THRESHOLD:
            row["level"], row["method"] = "INDIRECT", "sens"
            row["evidence"] = [_ref(evidence[best_i])]
            return row
    if req.get("category") == "COMPORTEMENTALE":
        row["level"] = "INCONNU"
    return row


_BAC = re.compile(r"bac\s*\+\s*(\d)", re.IGNORECASE)
_DEGREE_WORDS = {
    "master": 5,
    "ingenieur": 5,
    "mastere": 5,
    "licence": 3,
    "bachelor": 3,
    "bts": 2,
    "but": 3,
    "dut": 2,
    "doctorat": 8,
}


def _plain(text: str) -> str:
    """Minuscules sans accents, ponctuation remplacée par des espaces : les mots restent séparés."""
    decomposed = unicodedata.normalize("NFKD", text.casefold())
    return re.sub(r"[^a-z0-9+]+", " ", "".join(c for c in decomposed if not unicodedata.combining(c)))


def _level(text: str | None) -> int | None:
    """Niveau Bac+N le plus bas cité dans un texte (« Bac+3 à Bac+5 » → 3), ou déduit du nom du diplôme."""
    if not text:
        return None
    levels = [int(n) for n in _BAC.findall(text)]
    if not levels:
        words = set(_plain(text).split())
        levels = [v for word, v in _DEGREE_WORDS.items() if word in words]
    return min(levels) if levels else None


def degree_match(text: str, profile: dict[str, Any]) -> dict[str, Any] | None:
    """Niveau de diplôme : le plus haut niveau préparé ou obtenu doit atteindre le minimum demandé."""
    required = _level(text)
    if required is None:
        return None
    levels = [
        lv
        for ed in profile.get("education") or []
        for lv in [
            _level(
                " ".join(str(x) for x in (ed.get("degreeLevel"), ed.get("degree"), ed.get("program")) if x)
            )
        ]
        if lv
    ]
    best = max(levels, default=None)
    if best is None:
        return {"level": "INCONNU", "method": "niveau", "found": [], "evidence": []}
    sources = [
        {"section": "education", "id": ed.get("id"), "label": ed.get("degree") or ed.get("program") or ""}
        for ed in profile.get("education") or []
        if _level(" ".join(str(x) for x in (ed.get("degreeLevel"), ed.get("degree"), ed.get("program")) if x))
        == best
    ]
    return {
        "level": "EXACT" if best >= required else "ABSENT",
        "method": "niveau",
        "found": [f"Bac+{best}"],
        "terms": [f"Bac+{required}"],
        "evidence": sources[:2],
    }


def check_conditions(profile: dict[str, Any], analysis: dict[str, Any]) -> list[dict[str, Any]]:
    prefs = profile.get("preferences") or {}
    out = []
    contract = analysis.get("contractType")
    if contract:
        status = "OK" if contract == "ALTERNANCE" else "A_VERIFIER"
        out.append(
            {
                "key": "contract",
                "label": "Type de contrat",
                "offer": contract,
                "profile": "ALTERNANCE",
                "status": status,
            }
        )
    offer_start, my_start = analysis.get("startDate"), prefs.get("startDate")
    if offer_start or my_start:
        status = "INCONNU"
        if offer_start and my_start:
            gap = abs(_months(offer_start) - _months(my_start))
            status = "OK" if gap <= 1 else ("A_VERIFIER" if gap <= 3 else "INCOMPATIBLE")
        out.append(
            {
                "key": "start",
                "label": "Date de début",
                "offer": offer_start,
                "profile": my_start,
                "status": status,
            }
        )
    if analysis.get("rhythm") or prefs.get("rhythm"):
        same = (
            analysis.get("rhythm")
            and prefs.get("rhythm")
            and _fold(analysis["rhythm"]) == _fold(prefs["rhythm"])
        )
        out.append(
            {
                "key": "rhythm",
                "label": "Rythme",
                "offer": analysis.get("rhythm"),
                "profile": prefs.get("rhythm"),
                "status": "OK"
                if same
                else ("A_VERIFIER" if analysis.get("rhythm") and prefs.get("rhythm") else "INCONNU"),
            }
        )
    location = analysis.get("location")
    if location:
        wanted = [_fold(p) for p in prefs.get("locations") or []]
        folded = _fold(location)
        hit = any(w and (w in folded or folded in w) for w in wanted)
        idf = any(w in ("iledefrance", "idf") for w in wanted) and _is_idf(location)
        out.append(
            {
                "key": "location",
                "label": "Lieu",
                "offer": location,
                "profile": ", ".join(prefs.get("locations") or []) or None,
                "status": "OK" if hit or idf else ("A_VERIFIER" if wanted else "INCONNU"),
            }
        )
    return out


_IDF = (
    "paris",
    "nanterre",
    "boulogne",
    "levallois",
    "issy",
    "courbevoie",
    "puteaux",
    "saintdenis",
    "montreuil",
    "versailles",
    "creteil",
    "evry",
    "cergy",
    "massy",
    "rueil",
    "77",
    "78",
    "91",
    "92",
    "93",
    "94",
    "95",
    "75",
)


def _is_idf(location: str) -> bool:
    folded = _fold(location)
    return any(token in folded for token in _IDF)


def score(
    matrix: list[dict[str, Any]], keywords: list[dict[str, Any]], conditions: list[dict[str, Any]]
) -> dict[str, Any]:
    """Trois scores sur 100, chacun avec son détail ; « fit » les combine avec des poids fixes et publiés."""
    scored = [m for m in matrix if m["level"] in LEVEL_VALUE]
    weight = lambda m: m["importance"] * (2 if m["mandatory"] else 1)  # noqa: E731
    total = sum(weight(m) for m in scored)
    coverage = (
        round(100 * sum(weight(m) * LEVEL_VALUE[m["level"]] for m in scored) / total) if total else None
    )
    kw_total = sum(k["weight"] for k in keywords)
    kw_score = round(100 * sum(k["weight"] for k in keywords if k["found"]) / kw_total) if kw_total else None
    known = [c for c in conditions if c["status"] != "INCONNU"]
    cond_score = (
        round(
            100
            * sum(1.0 if c["status"] == "OK" else 0.5 if c["status"] == "A_VERIFIER" else 0.0 for c in known)
            / len(known)
        )
        if known
        else None
    )
    parts = {"requirements": coverage, "keywords": kw_score, "conditions": cond_score}
    available = {k: v for k, v in parts.items() if v is not None}
    weight_sum = sum(WEIGHTS[k] for k in available)
    fit = round(sum(WEIGHTS[k] * v for k, v in available.items()) / weight_sum) if weight_sum else None
    counts = {
        level: sum(1 for m in matrix if m["level"] == level)
        for level in ("EXACT", "PARTIEL", "INDIRECT", "ABSENT", "INCONNU")
    }
    return {
        "fit": fit,
        "requirementCoverage": coverage,
        "keywordCoverage": kw_score,
        "conditions": cond_score,
        "weights": WEIGHTS,
        "levels": counts,
    }


def priority(fit: int | None, blocking: list[str]) -> str:
    if fit is None:
        return "BASSE"
    if blocking:
        return "MOYENNE" if fit >= 60 else "BASSE"
    return "HAUTE" if fit >= 65 else "MOYENNE" if fit >= 40 else "BASSE"


def summary(matrix: list[dict[str, Any]], keywords: list[dict[str, Any]]) -> dict[str, list[str]]:
    strengths = [m["requirement"] for m in matrix if m["level"] == "EXACT"][:8]
    gaps = [
        m["requirement"]
        for m in sorted(matrix, key=lambda m: (-m["mandatory"], -m["importance"]))
        if m["level"] in ("ABSENT", "INDIRECT")
    ][:8]
    missing_keywords = [k["term"] for k in sorted(keywords, key=lambda k: -k["weight"]) if not k["found"]][
        :10
    ]
    return {"strengths": strengths, "gaps": gaps, "missingKeywords": missing_keywords}


def _sources(evidence: list[dict[str, Any]], found: list[str]) -> list[dict[str, Any]]:
    refs, seen = [], set()
    for term in found:
        key = _fold(term)
        for e in evidence:
            if key in _fold(e["text"]) and (e["section"], e["id"]) not in seen:
                seen.add((e["section"], e["id"]))
                refs.append(_ref(e))
                break
    return refs[:3]


def _ref(e: dict[str, Any]) -> dict[str, Any]:
    return {"section": e["section"], "id": e["id"], "label": e["label"], "text": e["text"][:200]}


def _cosine(a: list[float], b: list[float]) -> float:
    dot = sum(x * y for x, y in zip(a, b, strict=False))
    norm = math.sqrt(sum(x * x for x in a) * sum(y * y for y in b))
    return dot / norm if norm else 0.0


def _months(month: str) -> int:
    year, m = month.split("-")
    return int(year) * 12 + int(m)
