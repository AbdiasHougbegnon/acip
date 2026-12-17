"""Masquage de l'identité avant tout envoi au modèle, restitution par le code ensuite.

Le modèle peut tourner ailleurs que sur le PC (par exemple sur une VM d'école) : il ne doit recevoir ni e-mail, ni
téléphone, ni liens personnels, ni adresse postale, ni le nom déjà connu du candidat. Ces valeurs sont repérées
localement, remplacées par des marqueurs ([EMAIL_1], [TELEPHONE_1], [LIEN_1], [ADRESSE_1], [PRENOM], [NOM]), puis
remises à leur place dans le résultat. Ville et code postal restent visibles : ils servent à comparer les lieux.

Limite assumée : à la toute première extraction, le nom n'est pas encore connu et ne peut pas être reconnu de façon
fiable dans un texte libre ; il est masqué à partir de l'extraction suivante (nom enregistré dans le profil).
"""

import re
from dataclasses import dataclass, field
from typing import Any

_EMAIL = re.compile(r"[\w.+-]+@[\w-]+(?:\.[\w-]+)+")
_URL = re.compile(
    r"(?:https?://|www\.)\S+|\b(?:linkedin\.com|github\.com|gitlab\.com|behance\.net|dribbble\.com)/\S+",
    re.IGNORECASE,
)
# Numéros français (06 12 34 56 78, 06.12.34.56.78, +33 6 12…) et internationaux avec indicatif (+229 …).
# Volontairement strict : une plage de dates comme « 2024-09 2026-06 » ne doit pas être prise pour un numéro.
_PHONE = re.compile(
    r"(?<![\w+])(?:(?:\+33|0033)\s?[1-9]|0[1-9])(?:[\s.\-]?\d{2}){4}(?!\d)"
    r"|(?<![\w+])\+(?!33)\d{1,3}(?:[\s.\-]?\d{2,4}){2,5}(?!\d)"
)
_STREET = re.compile(
    r"\b\d{1,4}\s*(?:bis|ter)?\s*,?\s+(?:rue|avenue|av\.|boulevard|bd|chemin|all[ée]e|impasse|place|quai|route|"
    r"square|r[ée]sidence|lotissement|cit[ée])\b[^\n,;|]*",
    re.IGNORECASE,
)


@dataclass
class Masked:
    text: str
    values: dict[str, str] = field(default_factory=dict)  # marqueur -> valeur d'origine

    def of_kind(self, kind: str) -> list[str]:
        return [v for k, v in self.values.items() if k.startswith(f"[{kind}")]


def mask(text: str, known_names: list[str] | None = None) -> Masked:
    masked = Masked(text)
    _replace(masked, _EMAIL, "EMAIL")
    _replace(masked, _URL, "LIEN")
    _replace(masked, _STREET, "ADRESSE")
    _replace(masked, _PHONE, "TELEPHONE")
    for label, name in zip(("PRENOM", "NOM"), known_names or [], strict=False):
        if name and len(name.strip()) >= 2:
            pattern = re.compile(rf"(?<!\w){re.escape(name.strip())}(?!\w)", re.IGNORECASE)
            if pattern.search(masked.text):
                masked.values[f"[{label}]"] = name.strip()
                masked.text = pattern.sub(f"[{label}]", masked.text)
    return masked


def restore(value: Any, masked: Masked) -> Any:
    """Remet les valeurs d'origine à la place des marqueurs, dans toute la structure renvoyée par le modèle."""
    if isinstance(value, str):
        for marker, original in masked.values.items():
            value = value.replace(marker, original)
        return value
    if isinstance(value, list):
        return [restore(v, masked) for v in value]
    if isinstance(value, dict):
        return {k: restore(v, masked) for k, v in value.items()}
    return value


def _replace(masked: Masked, pattern: re.Pattern[str], kind: str, keep=lambda value: True) -> None:
    seen: dict[str, str] = {}

    def substitute(match: re.Match[str]) -> str:
        value = match.group(0).rstrip(".,;:)")
        trailing = match.group(0)[len(value) :]
        if not keep(value):
            return match.group(0)
        if value not in seen:
            seen[value] = f"[{kind}_{len(seen) + 1}]"
            masked.values[seen[value]] = value
        return seen[value] + trailing

    masked.text = pattern.sub(substitute, masked.text)
