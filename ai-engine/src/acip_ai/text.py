"""Petits outils de texte partagés : dates AAAA-MM, comparaison sans accents ni ponctuation, dédoublonnage."""

import re
import unicodedata

_MONTH = re.compile(r"^(\d{4})-(0[1-9]|1[0-2])$")
_SLASH = re.compile(r"^(0?[1-9]|1[0-2])[/.-](\d{4})$")


def month(value: str | None) -> str | None:
    """AAAA-MM, ou MM/AAAA converti ; toute autre forme devient null (une question le signalera)."""
    if not value:
        return None
    value = value.strip()
    if _MONTH.match(value):
        return value
    slash = _SLASH.match(value)
    if slash:
        return f"{slash.group(2)}-{int(slash.group(1)):02d}"
    return None


def _fold(value: str) -> str:
    """Minuscules, sans accents ni ponctuation ni espaces : compare « Démo S.A.S » et « demo sas »."""
    decomposed = unicodedata.normalize("NFKD", value.casefold())
    return re.sub(r"[\W_]+", "", "".join(c for c in decomposed if not unicodedata.combining(c)))


def _unique(values: list[str]) -> list[str]:
    seen: set[str] = set()
    out: list[str] = []
    for raw in values:
        value = raw.strip() if raw else ""
        key = _fold(value)
        if value and key not in seen:
            seen.add(key)
            out.append(value)
    return out


def without_long_dashes(value: str) -> str:
    """Aucun tiret long (—) ni demi-cadratin (–) dans un CV (choix de l'utilisateur) : virgule entre deux mots."""
    return re.sub(r"[\u2014\u2013]", "-", re.sub(r"\s*[\u2014\u2013]\s+", ", ", value))
