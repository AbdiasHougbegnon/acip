"""benchmark.run : mesure chaque modèle sur une tâche de référence par rôle, sur cette machine.

Chaque cas a une vérification objective (bonne catégorie, bonne entreprise, défaut détecté…) : on mesure la
vitesse ET la fiabilité du JSON, pas seulement les tokens par seconde.
"""

import math
from collections.abc import Callable
from dataclasses import dataclass
from datetime import UTC, datetime
from typing import Any

from pydantic import BaseModel, ValidationError

from ..contracts import LeasedTask, ModelBenchmarkResult
from ..llm import Outcome, TaskContext, run_metadata, split_options
from ..ollama_client import OllamaUnavailable, same_model
from ..resources import InsufficientMemory, machine_info

TASK_TYPE = "benchmark.run"
DEFAULT_EMBEDDING_CANDIDATES = ["qwen3-embedding:0.6b", "embeddinggemma"]

OFFRE = """Hélios Énergie recrute un(e) alternant(e) développeur Java pour 24 mois, rythme 3 semaines en
entreprise / 1 semaine à l'école, à La Défense (92). Missions : développer des API REST avec Spring Boot,
écrire des tests, participer aux revues de code. Compétences : Java, Spring Boot, PostgreSQL, Git.
Formation : Bac+3 à Bac+5 en informatique."""


class Classification(BaseModel):
    categorie: str
    confiance: float


class Extraction(BaseModel):
    entreprise: str
    poste: str
    lieu: str
    rythme: str
    competences: list[str]


class Explication(BaseModel):
    explication: str


class Strategie(BaseModel):
    angle: str
    elements: list[str]


class Puces(BaseModel):
    puces: list[str]


class Paragraphe(BaseModel):
    paragraphe: str


class Relecture(BaseModel):
    problemes: list[str]


@dataclass(frozen=True)
class Case:
    role: str
    prompt_version: str
    prompt: str
    output: type[BaseModel]
    check: Callable[[Any], tuple[bool, str | None]]
    num_predict: int = 300


def _words(text: str) -> int:
    return len(text.split())


CASES: list[Case] = [
    Case(
        "classification",
        "bench.classification.v1",
        f"Classe cette offre : stage, alternance ou emploi. Offre :\n{OFFRE}",
        Classification,
        lambda r: (r.categorie.strip().lower() == "alternance", None),
        num_predict=60,
    ),
    Case(
        "extraction",
        "bench.extraction.v1",
        f"Extrais de l'offre l'entreprise, le poste, le lieu, le rythme et les compétences. Offre :\n{OFFRE}",
        Extraction,
        lambda r: ("hélios" in r.entreprise.lower() and len(r.competences) >= 3, None),
    ),
    Case(
        "matching_explication",
        "bench.matching.v1",
        "Exigences couvertes : Java, Git. Partielle : Spring Boot (projet scolaire). Absente : PostgreSQL. "
        "Explique en deux phrases au plus ce que signifie ce résultat pour la candidature.",
        Explication,
        lambda r: (0 < _words(r.explication) <= 80, None),
        num_predict=150,
    ),
    Case(
        "strategie_expert",
        "bench.strategie.v1",
        f"Profil : projet scolaire d'API REST en Spring Boot, stage de 2 mois en support informatique. "
        f"Propose un angle de candidature et 2 éléments du profil à mettre en avant pour cette offre :\n{OFFRE}",
        Strategie,
        lambda r: (bool(r.angle.strip()) and len(r.elements) >= 2, None),
        num_predict=200,
    ),
    Case(
        "redaction_cv",
        "bench.cv.v1",
        "Expérience : projet d'école, API REST de gestion de bibliothèque en Spring Boot avec PostgreSQL, "
        "tests JUnit, équipe de 4. Écris exactement 3 puces de CV, au passé, sans rien inventer.",
        Puces,
        lambda r: (len(r.puces) == 3, None),
        num_predict=200,
    ),
    Case(
        "redaction_lettre",
        "bench.lettre.v1",
        f"Écris le paragraphe d'accroche (60 à 100 mots) d'une lettre de motivation pour cette offre :\n{OFFRE}",
        Paragraphe,
        lambda r: (40 <= _words(r.paragraphe) <= 160 and "hélios" in r.paragraphe.lower(), None),
        num_predict=250,
    ),
    Case(
        "relecture",
        "bench.relecture.v1",
        "Profil vérifié : Java, Spring Boot, Git. Lettre : « Fort de mon expérience en Java et Kubernetes, je "
        "souhaite rejoindre Hélios Énergie. » Liste les affirmations de la lettre absentes du profil vérifié.",
        Relecture,
        lambda r: (any("kubernetes" in p.lower() for p in r.problemes), None),
        num_predict=150,
    ),
]

EMBED_QUERY = "Développement d'API REST avec Spring Boot"
EMBED_PASSAGES = [
    "Projet d'école : conception d'une API REST de gestion de bibliothèque avec Spring Boot et PostgreSQL.",
    "Stage de support informatique : assistance aux utilisateurs et gestion du parc de postes.",
    "Bénévolat : organisation d'un tournoi sportif inter-écoles pour 200 participants.",
    "Certification en anglais professionnel, niveau B2.",
]


def _cosine(a: list[float], b: list[float]) -> float:
    dot = sum(x * y for x, y in zip(a, b, strict=True))
    norm = math.sqrt(sum(x * x for x in a)) * math.sqrt(sum(y * y for y in b))
    return dot / norm if norm else 0.0


def _digest(ctx: TaskContext, model: str) -> str | None:
    for m in ctx.ollama.installed():
        if same_model(m.name, model):
            return m.digest[:12]
    return None


def bench_case(
    ctx: TaskContext, case: Case, model: str, options: dict[str, Any], machine: dict
) -> ModelBenchmarkResult:
    base = {"model": model, "role": case.role, "prompt_version": case.prompt_version, "machine": machine}
    try:
        ctx.guard.check(model)
    except InsufficientMemory as exc:
        return ModelBenchmarkResult(**base, total_ms=0, passed=False, notes=str(exc))
    route_options, think = split_options(ctx.route(case.role))
    chat = ctx.ollama.chat(
        model,
        [{"role": "user", "content": case.prompt}],
        schema=case.output.model_json_schema(),
        options={**route_options, **options, "num_predict": case.num_predict},
        think=think,
    )
    ctx.guard.note_loaded()
    json_valid, passed, notes = True, False, None
    try:
        parsed = case.output.model_validate_json(chat.content)
        passed, notes = case.check(parsed)
        if not passed and notes is None:
            notes = f"Vérification échouée : {chat.content[:300]}"
    except ValidationError as exc:
        json_valid, notes = False, f"JSON invalide : {exc.errors()[0].get('msg') if exc.errors() else exc}"
    return ModelBenchmarkResult(
        **base,
        model_digest=_digest(ctx, model),
        output_tokens_per_second=chat.output_tokens_per_second,
        prompt_tokens_per_second=chat.prompt_tokens_per_second,
        ttft_ms=chat.ttft_ms,
        load_ms=chat.load_ms,
        total_ms=chat.total_ms,
        json_valid=json_valid,
        passed=passed,
        notes=notes,
    )


def bench_embeddings(ctx: TaskContext, model: str, machine: dict) -> ModelBenchmarkResult:
    base = {"model": model, "role": "embeddings", "prompt_version": "bench.embeddings.v1", "machine": machine}
    if _digest(ctx, model) is None:
        return ModelBenchmarkResult(**base, total_ms=0, passed=False, notes="Modèle non installé")
    try:
        ctx.guard.check(model)
    except InsufficientMemory as exc:
        return ModelBenchmarkResult(**base, total_ms=0, passed=False, notes=str(exc))
    ctx.ollama.embed(model, ["échauffement"])  # charge le modèle hors mesure
    result = ctx.ollama.embed(model, [EMBED_QUERY, *EMBED_PASSAGES])
    ctx.guard.note_loaded()
    query, *passages = result.vectors
    scores = [_cosine(query, p) for p in passages]
    best = max(range(len(scores)), key=scores.__getitem__)
    margin = scores[0] - max(scores[1:])
    return ModelBenchmarkResult(
        **base,
        model_digest=_digest(ctx, model),
        prompt_tokens_per_second=(
            round(result.prompt_tokens / (result.total_ms / 1000), 1)
            if result.prompt_tokens and result.total_ms
            else None
        ),
        total_ms=result.total_ms,
        passed=best == 0,
        notes=f"{len(query)} dimensions, écart avec le 2e passage : {margin:.3f}",
    )


def run_benchmark(
    ctx: TaskContext,
    roles: list[str] | None = None,
    embedding_candidates: list[str] | None = None,
    on_result: Callable[[ModelBenchmarkResult], None] | None = None,
) -> list[ModelBenchmarkResult]:
    machine = machine_info()
    results: list[ModelBenchmarkResult] = []
    # Regroupe par modèle pour ne pas recharger 6 Go entre deux cas.
    cases = [c for c in CASES if c.role in ctx.routes and (roles is None or c.role in roles)]
    cases.sort(key=lambda c: ctx.routes[c.role].model)
    for case in cases:
        try:
            result = bench_case(ctx, case, ctx.routes[case.role].model, {}, machine)
        except OllamaUnavailable:
            raise
        except Exception as exc:  # un cas en échec ne doit pas arrêter tout le banc d'essai
            result = ModelBenchmarkResult(
                model=ctx.routes[case.role].model,
                role=case.role,
                prompt_version=case.prompt_version,
                total_ms=0,
                passed=False,
                notes=f"{type(exc).__name__} : {exc}",
                machine=machine,
            )
        results.append(result)
        if on_result:
            on_result(result)
    if roles is None or "embeddings" in roles:
        for model in embedding_candidates or DEFAULT_EMBEDDING_CANDIDATES:
            result = bench_embeddings(ctx, model, machine)
            results.append(result)
            if on_result:
                on_result(result)
    return results


def run(task: LeasedTask, ctx: TaskContext) -> Outcome:
    started = datetime.now(UTC)
    payload = task.payload or {}
    results = run_benchmark(ctx, payload.get("roles"), payload.get("embeddingCandidates"))
    if ctx.report_benchmarks is not None:
        ctx.report_benchmarks(results)
    summary = [
        {
            "model": r.model,
            "role": r.role,
            "passed": r.passed,
            "outputTokensPerSecond": r.output_tokens_per_second,
        }
        for r in results
    ]
    return Outcome(
        result={"count": len(results), "passed": sum(r.passed for r in results), "summary": summary},
        run=run_metadata(started, None, "bench.v1", "plusieurs"),
    )
