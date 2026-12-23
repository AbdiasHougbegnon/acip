"""Remplissage d'un formulaire de candidature dans Chrome, par règles explicites, sans modèle.

Le navigateur est le Chrome installé (canal « chrome »), avec un profil dédié à ACIP : les connexions de
l'utilisateur à ses sites de candidature y restent, et ses données de navigation personnelles n'y sont pas.

Ce qui arrête toujours la soumission automatique et laisse la main à l'utilisateur :
- un CAPTCHA ou une vérification anti-robot (jamais contournés) ;
- une page de connexion ;
- une case de consentement obligatoire, sauf si l'utilisateur a autorisé son acceptation dans la configuration ;
- un champ obligatoire que les règles ne savent pas remplir ;
- une étape inconnue, ou qui ne bouge pas après le clic ;
- l'absence de confirmation après le clic : rien n'est alors déclaré envoyé.

Un formulaire peut avoir plusieurs étapes (coordonnées, questions, récapitulatif) : chacune passe par les mêmes contrôles.
"""

import contextlib
import re
from dataclasses import dataclass, field
from pathlib import Path
from typing import Any
from urllib.parse import urlparse

CAPTCHA = re.compile(
    r"recaptcha|hcaptcha|turnstile|captcha|challenges\.cloudflare|arkoselabs|funcaptcha", re.I
)
APPLY = re.compile(
    r"^\s*(postuler|je postule|candidater|apply|apply now|déposer (ma|une) candidature)\b", re.I
)
SUBMIT = re.compile(
    r"(envoyer|postuler|soumettre|valider (ma|la) candidature|continuer|suivant|submit|apply|send|continue|next)",
    re.I,
)
# Boutons d'un formulaire qui ne font pas avancer la candidature.
NOT_NEXT = re.compile(
    r"retour|pr[ée]c[ée]dent|annuler|modifier|supprimer|ajouter|brouillon|\b(avec|with|back|previous|cancel|edit)\b",
    re.I,
)
# Sur une étape sans champ (récapitulatif), seul un bouton qui parle explicitement de la candidature est cliqué.
FINAL = re.compile(
    r"(envoyer|soumettre|valider|confirmer|finaliser|transmettre) (ma|la|votre) candidature|submit (my |your )?application",
    re.I,
)
MAX_STEPS = 6
ABOUT_APPLICATION = re.compile(r"candidat|postul|recrut|application|motivation", re.I)
DECOY = re.compile(r"alerte|newsletter|recherche|cookie|m[ée]tier.*lieu", re.I)
# Tant que l'adresse n'est pas confirmée, le site peut garder la candidature sans la transmettre.
EMAIL_CHECK = re.compile(
    r"(confirme[rz]?|valide[rz]?|v[ée]rifie[rz]?|activer?z?) (votre|ton) (adresse )?(e-?mail|courriel|compte)"
    r"|(confirm|verify) your (e-?mail|account)",
    re.I,
)
CONFIRMED = re.compile(
    r"(merci pour votre candidature"
    r"|(?<!une fois votre )(?<!une fois la )(?<!une fois ta )candidature "
    r"(a bien été |a été |est bien |est |bien )?(reçue|envoyée|transmise|enregistrée|prise en compte)\b"
    r"|thank you for (applying|your application)|application (has been )?(received|submitted|sent))",
    re.I,
)
# Sites dont les conditions interdisent le remplissage par script : refusés par défaut, autorisés seulement si
# l'utilisateur l'a demandé (ACIP_ALLOW_RESTRICTED_SITES). CAPTCHA et connexion arrêtent l'agent dans tous les cas.
FORBIDDEN_HOSTS = ("linkedin.com", "indeed.com", "indeed.fr", "glassdoor.com", "glassdoor.fr")
CONSENT = re.compile(
    r"(j'accepte|accepte|consent|rgpd|gdpr|politique de confidentialit|privacy|conditions)", re.I
)

# Règles « libellé du champ → valeur ». L'ordre compte : le premier motif reconnu gagne.
FIELD_RULES: list[tuple[str, re.Pattern[str]]] = [
    ("email", re.compile(r"e-?mail|courriel", re.I)),
    ("phone", re.compile(r"t[ée]l[ée]phone|phone|mobile|portable", re.I)),
    ("firstName", re.compile(r"pr[ée]nom|first.?name|given.?name|firstname", re.I)),
    ("lastName", re.compile(r"(^|\b|_)nom(\b|_|$)|last.?name|family.?name|surname|lastname", re.I)),
    ("fullName", re.compile(r"nom complet|full.?name|^name$|votre nom", re.I)),
    ("postalCode", re.compile(r"code.?postal|postal|zip", re.I)),
    ("city", re.compile(r"ville|city|localit", re.I)),
    ("address", re.compile(r"adresse|address", re.I)),
    ("linkedin", re.compile(r"linkedin", re.I)),
    ("github", re.compile(r"github", re.I)),
    ("portfolio", re.compile(r"portfolio|site (web|personnel)|website", re.I)),
    ("letter", re.compile(r"lettre|motivation|cover|message|pr[ée]sentez|commentaire", re.I)),
]
CV_FILE = re.compile(r"\bcv\b|resume|résumé|curriculum", re.I)
LETTER_FILE = re.compile(r"lettre|motivation|cover", re.I)


@dataclass
class Applicant:
    values: dict[str, str]
    cv_pdf: Path
    letter_pdf: Path | None


@dataclass
class Outcome:
    status: str  # SUBMITTED, NEEDS_USER, FAILED
    reason: str
    filled: list[str] = field(default_factory=list)
    confirmation: str | None = None
    screenshot: str | None = None


def match_field(label: str) -> str | None:
    for key, pattern in FIELD_RULES:
        if pattern.search(label):
            return key
    return None


def _label(page: Any, element: Any) -> str:
    """Texte qui décrit un champ : libellé associé, aria-label, placeholder, name, id."""
    return element.evaluate(
        """(el) => {
            const parts = [];
            if (el.id) { const l = document.querySelector(`label[for="${CSS.escape(el.id)}"]`); if (l) parts.push(l.innerText); }
            const parent = el.closest('label'); if (parent) parts.push(parent.innerText);
            for (const a of ['aria-label', 'placeholder', 'name', 'id', 'title']) { const v = el.getAttribute(a); if (v) parts.push(v); }
            const by = el.getAttribute('aria-labelledby');
            if (by) by.split(/\\s+/).forEach(i => { const n = document.getElementById(i); if (n) parts.push(n.innerText); });
            return parts.join(' ');
        }"""
    )


def _captcha_shown(page: Any) -> bool:
    """Une vérification est-elle réellement affichée ? Le code anti-robot invisible (badge, score) ne compte pas."""
    for frame in page.frames:
        url = frame.url or ""
        if not CAPTCHA.search(url) or "size=invisible" in url:
            continue
        try:
            if frame.frame_element().is_visible():
                return True
        except Exception:
            continue
    selectors = (
        "[class*=captcha i]:not(.grecaptcha-badge):visible, [id*=captcha i]:visible, "
        ".g-recaptcha:visible, .h-captcha:visible, .cf-turnstile:visible"
    )
    return page.locator(selectors).count() > 0


def _blocked(page: Any) -> str | None:
    if _captcha_shown(page):
        return "CAPTCHA ou vérification anti-robot : à faire par toi."
    if page.locator("input[type=password]:visible").count():
        return "Page de connexion : connecte-toi dans le profil Chrome d'ACIP, puis relance l'envoi."
    return None


def _form_score(page: Any, form: Any) -> int:
    """Un vrai formulaire de candidature a un champ fichier ou au moins deux champs reconnus."""
    fields = form.locator("input:visible, textarea:visible")
    if not fields.count():
        return 0  # formulaire encore caché (ouvert par « Postuler ») : il ne compte pas
    score = form.locator("input[type=file]").count() * 3
    for i in range(min(fields.count(), 40)):
        el = fields.nth(i)
        kind = (el.get_attribute("type") or "text").lower()
        if kind in ("hidden", "submit", "button", "file", "image", "reset", "checkbox", "radio", "search"):
            continue
        if kind in ("email", "tel") or match_field(_label(page, el)):
            score += 1
    return score


def _application_form(page: Any) -> Any | None:
    """Le formulaire qui ressemble le plus à une candidature (et pas la recherche, les cookies, l'alerte e-mail)."""
    best, best_score = None, 1
    forms = page.locator("form")
    for i in range(min(forms.count(), 15)):
        form = forms.nth(i)
        score = _form_score(page, form)
        if score > best_score:
            best, best_score = form, score
    return best


def fill_and_submit(
    page: Any,
    url: str,
    applicant: Applicant,
    *,
    click_submit: bool,
    accept_consent: bool,
    shot: Path,
    allow_restricted: bool = False,
) -> Outcome:
    """Remplit et envoie ; chaque arrêt laisse une capture de ce que l'agent voyait."""
    outcome = _fill_and_submit(
        page,
        url,
        applicant,
        click_submit=click_submit,
        accept_consent=accept_consent,
        shot=shot,
        allow_restricted=allow_restricted,
    )
    if outcome.status != "SUBMITTED" and not outcome.screenshot:
        with contextlib.suppress(Exception):
            shown = page.context.pages[-1]  # le site a pu continuer dans un nouvel onglet
            if not shown.url.startswith("about:"):
                shown.screenshot(path=str(shot), full_page=True)
                outcome.screenshot = str(shot)
    return outcome


def _fill_and_submit(
    page: Any,
    url: str,
    applicant: Applicant,
    *,
    click_submit: bool,
    accept_consent: bool,
    shot: Path,
    allow_restricted: bool,
) -> Outcome:
    host = (urlparse(url).hostname or "").lower()
    if not allow_restricted and _restricted(host):
        return Outcome(
            "NEEDS_USER",
            f"{host} interdit le remplissage par robot : postule toi-même avec les documents prêts dans la fiche.",
        )
    page.goto(url, wait_until="domcontentloaded", timeout=45_000)
    page.wait_for_timeout(1_500)
    if reason := _blocked(page):
        return Outcome("NEEDS_USER", reason)

    # Pas encore de formulaire : un bouton « Postuler » l'ouvre souvent.
    form = _application_form(page)
    if form is None:
        button = page.get_by_role("button", name=APPLY).or_(page.get_by_role("link", name=APPLY)).first
        if button.count():
            button.click()
            page.wait_for_timeout(2_000)
            if reason := _blocked(page):
                return Outcome("NEEDS_USER", reason)
            form = _application_form(page)
    if form is None:
        return Outcome(
            "NEEDS_USER",
            f"Aucun formulaire de candidature reconnu sur la page ({page.locator('form').count()} formulaire(s) vu(s), "
            "aucun ne demande un CV ou deux de tes coordonnées) : candidature à faire à la main.",
        )
    filled: list[str] = []
    for step in range(1, MAX_STEPS + 1):
        if form is not None and (
            stop := _fill_step(form, page, applicant, filled, accept_consent=accept_consent)
        ):
            return stop
        if not click_submit:
            return Outcome(
                "NEEDS_USER", "Formulaire rempli ; l'envoi final est réservé à toi (réglage).", filled
            )
        button = _next_button(form) if form is not None else _final_button(page)
        if button is None:
            if step == 1:
                reason = "Bouton d'envoi introuvable dans le formulaire de candidature."
            else:
                reason = (
                    "Pas de message de confirmation après l'envoi "
                    f"(étape {step} non reconnue) : vérifie dans Chrome avant de déclarer la candidature envoyée."
                )
            return Outcome("NEEDS_USER", reason, filled)
        before, state = page.inner_text("body"), _state(page)
        button.click()
        page = _settle(page)
        with contextlib.suppress(Exception):
            page.screenshot(path=str(shot), full_page=True)
        text = page.inner_text("body")
        if (check := EMAIL_CHECK.search(text)) and check.group(0) not in before:
            return Outcome(
                "NEEDS_USER",
                "Le site demande de confirmer ton adresse e-mail : ouvre le message reçu, puis vérifie que la "
                "candidature est bien partie.",
                filled,
            )
        if (found := CONFIRMED.search(text)) and found.group(0) not in before:
            start = max(0, found.start() - 60)
            return Outcome(
                "SUBMITTED",
                "Confirmation reçue.",
                filled,
                text[start : found.end() + 120].strip(),
                str(shot) if shot.exists() else None,
            )
        if reason := _blocked(page):
            return Outcome("NEEDS_USER", f"Après le clic (étape {step}) : " + reason, filled)
        host = (urlparse(page.url).hostname or "").lower()
        if not allow_restricted and _restricted(host):
            return Outcome("NEEDS_USER", f"La candidature continue sur {host}, à finir par toi.", filled)
        if _state(page) == state:
            return Outcome(
                "NEEDS_USER",
                f"L'étape {step} n'avance pas après le clic{_page_errors(page)} : à vérifier par toi.",
                filled,
            )
        form = _following_form(page)
    return Outcome("NEEDS_USER", f"Plus de {MAX_STEPS} étapes sans confirmation : à finir par toi.", filled)


def _following_form(page: Any) -> Any | None:
    """L'étape suivante : coordonnées, récapitulatif, ou questions qui parlent de la candidature (pas une alerte)."""
    if (form := _application_form(page)) is not None:
        return form
    if (button := _final_button(page)) is not None:
        form = button.locator("xpath=ancestor::form[1]")
        return form if form.count() else None
    forms = page.locator("form")
    for i in range(min(forms.count(), 15)):
        form = forms.nth(i)
        if not form.locator("input:visible, textarea:visible, select:visible").count():
            continue
        text = form.inner_text()
        if ABOUT_APPLICATION.search(text) and not DECOY.search(text) and _next_button(form) is not None:
            return form
    return None


def _restricted(host: str) -> bool:
    return any(host == h or host.endswith("." + h) for h in FORBIDDEN_HOSTS)


def _settle(page: Any) -> Any:
    """Attend la page suivante, y compris si le site l'ouvre dans un nouvel onglet."""
    page.wait_for_timeout(1_000)
    page = page.context.pages[-1]
    # Certaines pages ne se stabilisent jamais : on lit le texte quand même.
    with contextlib.suppress(Exception):
        page.wait_for_load_state("networkidle", timeout=15_000)
    page.wait_for_timeout(1_000)
    return page


def _state(page: Any) -> tuple:
    """Ce qui distingue une étape de la suivante : adresse, titres, champs et boutons affichés."""
    return (
        page.url,
        page.evaluate(
            """() => [...document.querySelectorAll('h1,h2,h3,legend,input,select,textarea,button')]
                .filter(e => e.offsetParent && !e.closest('[role=alert]'))
                .map(e => /^(INPUT|SELECT|TEXTAREA)$/.test(e.tagName) ? e.type + ':' + (e.name || e.id) : e.innerText.trim())
                .join('|')"""
        ),
    )


def _page_errors(page: Any) -> str:
    shown = page.locator("[role=alert]:visible, [class*=error i]:visible, .invalid-feedback:visible")
    texts = [t for i in range(min(shown.count(), 5)) if (t := " ".join(shown.nth(i).inner_text().split()))]
    return f" (« {' ; '.join(dict.fromkeys(texts))[:200]} »)" if texts else ""


def _button_text(button: Any) -> str:
    return button.evaluate("e => (e.innerText || e.value || e.getAttribute('aria-label') || '').trim()")


def _next_button(form: Any) -> Any | None:
    """Le bouton qui fait avancer : type submit d'abord, sinon un libellé reconnu ; jamais « Retour »."""
    buttons = form.locator("button[type=submit]:visible, input[type=submit]:visible")
    for i in range(buttons.count()):
        if not NOT_NEXT.search(_button_text(buttons.nth(i))):
            return buttons.nth(i)
    buttons = form.get_by_role("button", name=SUBMIT)
    for i in range(buttons.count()):
        if buttons.nth(i).is_visible() and not NOT_NEXT.search(_button_text(buttons.nth(i))):
            return buttons.nth(i)
    return None


def _final_button(page: Any) -> Any | None:
    buttons = page.get_by_role("button", name=FINAL)
    for i in range(buttons.count()):
        if buttons.nth(i).is_visible():
            return buttons.nth(i)
    return None


def _wait_for_upload(page: Any) -> None:
    """Le site envoie souvent le CV dès qu'il est choisi : cliquer trop tôt ferait partir la candidature sans lui."""
    page.wait_for_timeout(500)
    with contextlib.suppress(Exception):
        page.wait_for_load_state("networkidle", timeout=20_000)
    with contextlib.suppress(Exception):
        page.wait_for_function(
            "() => ![...document.querySelectorAll('[aria-busy=true], progress')].some(e => e.offsetParent)",
            timeout=20_000,
        )


def _fill_step(
    form: Any, page: Any, applicant: Applicant, filled: list[str], *, accept_consent: bool
) -> Outcome | None:
    """Remplit l'étape affichée ; rend un arrêt si elle demande quelque chose que les règles ne savent pas donner."""
    form_fields = form.locator("input:visible, textarea:visible, select:visible")

    missing: list[str] = []
    files = form.locator("input[type=file]")
    file_count = files.count()
    for i in range(file_count):
        el = files.nth(i)
        label = _label(page, el)
        if LETTER_FILE.search(label) and applicant.letter_pdf:
            el.set_input_files(str(applicant.letter_pdf))
            filled.append("lettre (PDF)")
        elif CV_FILE.search(label) or file_count == 1:
            el.set_input_files(str(applicant.cv_pdf))
            filled.append("CV (PDF)")
    if file_count:
        _wait_for_upload(page)

    for i in range(form_fields.count()):
        el = form_fields.nth(i)
        kind = (el.get_attribute("type") or el.evaluate("e => e.tagName")).lower()
        if kind in ("hidden", "submit", "button", "file", "image", "reset"):
            continue
        label = _label(page, el)
        required = el.evaluate("e => e.required || e.getAttribute('aria-required') === 'true'")
        if kind in ("checkbox", "radio"):
            if kind == "checkbox" and CONSENT.search(label) and required:
                if not accept_consent:
                    return Outcome(
                        "NEEDS_USER",
                        f"Case de consentement obligatoire : « {label.strip()[:120]} ». À cocher par toi.",
                        filled,
                    )
                el.check()
                filled.append("consentement")
            elif required and not el.evaluate(
                "e => e.checked || (e.type === 'radio' && [...document.getElementsByName(e.name)].some(x => x.checked))"
            ):
                question = el.evaluate("e => e.closest('fieldset')?.querySelector('legend')?.innerText || ''")
                text = (question or label).strip()[:80] or kind
                if text not in missing:
                    missing.append(text)
            continue
        if el.input_value():
            continue
        key = "email" if kind == "email" else "phone" if kind == "tel" else match_field(label)
        value = applicant.values.get(key or "")
        if key == "fullName" and not value:
            value = " ".join(
                x for x in (applicant.values.get("firstName"), applicant.values.get("lastName")) if x
            )
        if value:
            if kind == "select" or el.evaluate("e => e.tagName") == "SELECT":
                if required:
                    missing.append(label.strip()[:80])
                continue
            el.fill(value)
            filled.append(key or "?")
        elif required:
            missing.append(label.strip()[:80] or kind)

    if missing:
        return Outcome("NEEDS_USER", "Champs obligatoires non reconnus : " + " ; ".join(missing), filled)
    return None
