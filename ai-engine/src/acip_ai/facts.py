"""Faits du profil réutilisés par plusieurs traitements : preuves citables et niveau de diplôme (Bac+N)."""

import re
import unicodedata
from typing import Any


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


_BAC = re.compile(r"bac\s*\+\s*(\d)", re.IGNORECASE)
_DEGREE_WORDS = {
    "master": 5,
    "ingenieur": 5,
    "mastere": 5,
    "licence": 3,
    "bachelor": 3,
    "bts": 2,
    "dut": 2,  # « but » (BUT) exclu : c'est aussi un mot courant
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
        plain = _plain(text)
        if re.search(r"\b(?:master 1|m1)\b", plain):
            return 4
        if re.search(r"\b(?:master 2|m2)\b", plain):
            return 5
        words = set(plain.split())
        levels = [v for word, v in _DEGREE_WORDS.items() if word in words]
    return min(levels) if levels else None
