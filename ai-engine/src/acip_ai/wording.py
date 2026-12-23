"""Formules que l'accroche et la lettre exagèrent : elles sont ramenées aux faits verrouillés du profil.

Rien n'est bloqué ni retiré : « Ingénieur » devient « Élève ingénieur » tant que le diplôme est en cours, « bilingue en
anglais » devient le niveau du profil, « expert » disparaît, et aucun accord à double genre ne reste."""

import re
from typing import Any

from .text import _fold, plain_title

_ENGINEER = re.compile(r"\bing[ée]nieur", re.IGNORECASE)
_SELF_ENGINEER = re.compile(
    r"(?P<start>(?:^|(?<=[.!?]\s))|\bje suis (?:un |une )?|\bprofil d['’]\s*)"
    r"(?P<word>ing[ée]nieure?)(?:\(e\))?(?=[\s,])",
    re.IGNORECASE,
)
_GRADUATE = re.compile(
    r"\b(ing[ée]nieure?)\s+dipl[ôo]m[ée]e?(?:\(e\))?(?:\s+(?:d['’]une|de l['’])\s*[ée]cole(?:\s+d['’]ing[ée]nieurs?)?)?",
    re.IGNORECASE,
)
# « un expert », « d'experts », « l'expert » désignent quelqu'un d'autre.
_EXPERT = re.compile(
    r"(?<!un )(?<!une )(?<!\w['’])\bexpert(?:e|\(e\))?\s+(?P<prep>en\s+|dans\s+|de\s+|du\s+|des\s+|d['’]\s*)?(?=\w)",
    re.IGNORECASE,
)
_AT_EASE = {"en": "en", "dans": "dans", "du": "avec le", "des": "avec les"}
_BELOW_FLUENT = re.compile(r"^\s*([AB][12])\b", re.IGNORECASE)
_NEUTRAL = {
    "rigoureux": "de nature rigoureuse",
    "curieux": "de nature curieuse",
    "sérieux": "de nature sérieuse",
    "motivé": "avec une forte motivation",
    "organisé": "avec un bon sens de l'organisation",
    "passionné": "avec un vif intérêt",
    "impliqué": "avec implication",
    "intéressé": "avec un intérêt",
    "discret": "de nature discrète",
    "conscient": "en ayant conscience",
}
DOUBLE_GENDER = re.compile(r"\b([^\W\d_]+)\((?:e|se|ve|ne|le|te|trice|euse|rice)\)", re.IGNORECASE)

# « rigoureux et bilingue » : aucune langue citée, donc rien ne dit que c'est faux. « Bilingue en français » reste.
_BARE_BILINGUAL = re.compile(
    r"(?P<and>\s+et\s+)?\bbilingue\b(?=\s*(?:[,.;:!)]|$)|\s+(?:et|je|avec|pour|dans)\b)", re.IGNORECASE
)
# « le poste d'Assistant(e) veille » : c'est l'intitulé de l'offre, pas une qualité du candidat.
_JOB_NAME = re.compile(
    r"\b(?:poste|stage|offre|alternance|rôle|fonctions?|mission|en tant)\s+(?:qu['’]\s*|que\s+|d['’]\s*|de\s+)"
    r"[«\s]*[^\W\d_]+\([a-z]{1,5}\)",
    re.IGNORECASE,
)

NEUTRAL_RULE = (
    "N'écris aucune forme à double genre (« motivé(e) », « rigoureux(se) ») ni d'adjectif accordé au genre du candidat, "
    "qui n'est pas connu : tourne la phrase autrement (« avec rigueur »)."
)


def _like(source: str, text: str) -> str:
    return text[:1].upper() + text[1:] if source[:1].isupper() else text


def studies_engineering(profile: dict[str, Any]) -> bool:
    """Un cycle d'ingénieur en cours, et aucun diplôme d'ingénieur déjà obtenu."""
    programs = [
        (bool(e.get("current")), f"{e.get('degree') or ''} {e.get('program') or ''}")
        for e in profile.get("education") or []
    ]
    found = [current for current, name in programs if _ENGINEER.search(name)]
    return bool(found) and all(found)


def language_rule(profile: dict[str, Any]) -> str:
    """La consigne donnée aux agents : le niveau exact, jamais mieux."""
    levels = [
        f"{x['name']} {x['level']}"
        for x in profile.get("languages") or []
        if x.get("level") and x.get("name")
    ]
    return (
        f"Langues, à ne jamais surestimer : {', '.join(levels)}."
        if levels
        else "Ne cite aucun niveau de langue."
    )


def _exact_language(text: str, name: str, level: str) -> str:
    lang = re.escape(name.lower())
    high = r"(?:bilingue|courant|fluide)"
    text = re.sub(
        rf"\bbilingue\s+(?:en\s+)?{lang}\b",
        lambda m: _like(m.group(0), f"avec un niveau {level} en {name.lower()}"),
        text,
        flags=re.IGNORECASE,
    )
    text = re.sub(
        rf"\bbilingue\s+([^\W\d_]+)\s*(?:/|-|et)\s*{lang}\b",
        lambda m: _like(m.group(0), f"{m.group(1).lower()} et {name.lower()} (niveau {level})"),
        text,
        flags=re.IGNORECASE,
    )
    text = _BARE_BILINGUAL.sub(
        lambda m: (
            (", " if m["and"] else "")
            + _like(m.group(0).strip(), f"avec un niveau {level} en {name.lower()}")
        ),
        text,
    )
    return re.sub(rf"\b({lang})\s+{high}\b", rf"\1 (niveau {level})", text, flags=re.IGNORECASE)


def exact_wording(text: str, profile: dict[str, Any]) -> str:
    """Le même texte, sans titre, niveau de langue ni qualité que le profil ne prouve pas."""
    text = re.sub(
        r"\bmon expertise en (?:bases (?=en\b))?",
        lambda m: _like(m.group(0), "mes bases " if "bases" in m.group(0).lower() else "mes compétences en "),
        text,
        flags=re.IGNORECASE,
    )
    text = re.sub(r"(ing[ée]nieure? en) cycle ing[ée]nieur (?=\w)", r"\1 ", text, flags=re.IGNORECASE)
    text = _JOB_NAME.sub(lambda m: plain_title(m.group(0)), text)
    if studies_engineering(profile):
        # « Ingénieur diplômé d'une école » est faux tant que l'école n'est pas finie.
        text = _GRADUATE.sub(r"\1 en formation", text)
        text = _SELF_ENGINEER.sub(lambda m: m["start"] + _like(m["word"], "élève ingénieur"), text)
    for language in profile.get("languages") or []:
        level = _BELOW_FLUENT.match(language.get("level") or "")
        if level and language.get("name"):
            text = _exact_language(text, language["name"], level.group(1).upper())
    text = _EXPERT.sub(
        lambda m: _like(m.group(0), f"à l'aise {_AT_EASE.get((m['prep'] or '').strip().lower(), 'avec')} "),
        text,
    )
    text = re.sub(
        r"\b(motivé|passionné|intéressé)\((?:e)\)\s+par\b", r"\1(e) pour", text, flags=re.IGNORECASE
    )
    text = DOUBLE_GENDER.sub(lambda m: _like(m.group(1), _NEUTRAL.get(m.group(1).lower(), m.group(0))), text)
    # « je suis avec un niveau B2 » se dit « j'ai un niveau B2 ».
    text = re.sub(
        r"\bje suis avec (?=une? )", lambda m: _like(m.group(0), "j'ai "), text, flags=re.IGNORECASE
    )
    return re.sub(
        r"\bje suis avec\b", lambda m: _like(m.group(0), "je travaille avec"), text, flags=re.IGNORECASE
    )


_LEVEL_PREFIX = re.compile(
    r"^(?:bases?|notions?|connaissances?|maîtrise|pratique|expertise)\s+(?:en\s+|de\s+|du\s+|des\s+|d['’]\s*)",
    re.IGNORECASE,
)


def joined_parts(term: str) -> list[str]:
    """« Word et Excel » → [« Word », « Excel »] ; un terme simple → []."""
    bare = _LEVEL_PREFIX.sub("", term)  # « Bases en Python ou C++ » → « Python », « C++ »
    parts = [p.strip() for p in re.split(r"\s+(?:et|ou)\s+|\s*[,/&]\s*", bare) if p.strip()]
    return parts if len(parts) > 1 or bare != term else []


def without_joined_skills(items: list[str], known: set[str]) -> list[str]:
    """« Word et Excel » répète « Word » et « Excel » quand les deux sont déjà cités."""
    present = known | {_fold(i) for i in items}
    kept = []
    for item in items:
        parts = [_fold(p) for p in joined_parts(item)]
        if not parts or not all(p in present for p in parts):
            kept.append(item)
    return kept
