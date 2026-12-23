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


_TITLE_NOISE = re.compile(
    r"\(?\b(?:h\s*/\s*f|f\s*/\s*h|m\s*/\s*f|f\s*/\s*m|h/f/x)\b\)?|\bcdi\b|\bcdd\b", re.IGNORECASE
)


_TITLE_GENDER = re.compile(r"(?<=\w)\((?:e|se|ve|ne|le|te|trice|euse|rice)\)", re.IGNORECASE)


def plain_title(title: str) -> str:
    """« Assistant(e) veille » → « Assistant veille » : l'intitulé du poste, sans la forme à double genre."""
    return _TITLE_GENDER.sub("", title)


_CONTRACT_PREFIX = re.compile(
    r"^\W*(?:alternance|apprentissage|stagiaire|stage)\b\W*(?:pfe\b\W*)?(?:(?:de\s+)?fin\s+d['’]\s*[ée]tudes?\b"
    r"(?:\s+(?:d['’]\s*)?ing[ée]nieure?)?)?\W*(?:en\s+|de\s+|d['’]\s*)?",
    re.IGNORECASE,
)


def clean_offer_title(offer_title: str) -> str:
    """Intitulé d'offre sans le bruit des annonces : « Alternance … - Paris H/F » → « Administrateur Systèmes »,
    « Stage de fin d'étude ingénieur - Traitement de données » → « Traitement de données »."""
    clean = _TITLE_NOISE.sub("", without_long_dashes(plain_title(offer_title)))
    clean = re.sub(r"\s{2,}", " ", re.sub(r"\s*\([^)]*\)", "", clean)).strip(" -,:|")
    clean = _CONTRACT_PREFIX.sub("", clean)
    # « … - Paris », « … | CDI » : lieu ou contrat après un séparateur.
    clean = re.split(r"\s+[-|,]\s+", clean)[0].strip()
    return tidy_title(clean[:1].upper() + clean[1:])


_ACRONYMS = re.compile(r"\b(ai|ia|llm|ml|nlp|sql|api|bi|si|it)\b", re.IGNORECASE)


def tidy_title(title: str) -> str:
    """Sigles en capitales dans un intitulé : « Stagiaire ai Engineer » → « AI Engineer ». Jamais sur une phrase."""
    return _ACRONYMS.sub(lambda m: m.group(0).upper(), title)


def _words(value: str) -> list[str]:
    decomposed = unicodedata.normalize("NFKD", value.casefold())
    return re.findall(r"[^\W_]+", "".join(c for c in decomposed if not unicodedata.combining(c)))


def has_term(text: str, term: str) -> bool:
    """Le terme figure-t-il dans le texte ? Un terme court (« IA », « AST », « CI/CD ») doit être un mot entier :
    sans cela, « AST » serait trouvé dans « infrastructures » et « IA » dans « média »."""
    key = _fold(term)
    if not key:
        return False
    if len(key) > 4:
        return key in _fold(text)
    words = _words(text)
    span = max(1, len(_words(term)))
    return any(
        "".join(words[i : i + n]) in (key, key + "s") for n in {1, span} for i in range(len(words) - n + 1)
    )


def copied_run(text: str, sources: list[str], size: int = 7) -> str | None:
    """Le plus long passage d'au moins `size` mots de suite repris d'une source, sinon None. Un terme technique ou un
    intitulé est plus court : le citer n'est pas recopier."""
    known = {tuple(w[i : i + size]) for w in map(_words, sources) for i in range(len(w) - size + 1)}
    words, best, start = _words(text), (0, 0), None
    for i in range(len(words) - size + 2):
        if i <= len(words) - size and tuple(words[i : i + size]) in known:
            start = i if start is None else start
            continue
        if start is not None and i - 1 + size - start > best[1] - best[0]:
            best = (start, i - 1 + size)
        start = None
    return " ".join(words[best[0] : best[1]]) if best[1] else None


def same_statement(a: str, b: str) -> bool:
    """Deux phrases qui disent la même chose, à quelques mots près."""
    left, right = ({w for w in _words(x) if len(w) > 3} for x in (a, b))
    small = min(len(left), len(right))
    return small >= 4 and len(left & right) / small >= 0.8
