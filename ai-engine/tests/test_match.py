"""Matching profil/offre : niveaux par règles explicites, sens jamais pris pour une preuve, scores vérifiables."""

from conftest import BACKEND, OLLAMA, leased_task
from test_worker import body, make_worker

from acip_ai.pipelines.match import compute, degree_match, priority, profile_evidence

PROFILE = {
    "education": [
        {"id": "ed1", "school": "École Démo", "degree": "Cycle ingénieur", "degreeLevel": "Bac+5"},
        {"id": "ed2", "school": "Université Démo", "degree": "Licence informatique", "degreeLevel": "Bac+3"},
    ],
    "experiences": [
        {
            "id": "x1",
            "company": "Démo SAS",
            "title": "Développeur",
            "missions": ["Développement d'API REST en Java"],
            "technologies": ["Java", "Spring Boot", "Docker"],
        },
    ],
    "skills": [{"id": "s1", "name": "SQL"}, {"id": "s2", "name": "PowerShell"}],
    "languages": [{"id": "l1", "name": "Anglais", "level": "B2"}],
    "preferences": {
        "rhythm": "3 semaines / 1 semaine",
        "startDate": "2027-09",
        "locations": ["Île-de-France"],
    },
}

ANALYSIS = {
    "contractType": "ALTERNANCE",
    "startDate": "2027-09",
    "rhythm": "3 semaines / 1 semaine",
    "location": "Nanterre (92)",
    "requirements": [
        {"text": "Maîtrise de Java et de SQL", "category": "TECHNIQUE", "mandatory": True, "importance": 3},
        {"text": "Docker et Kubernetes", "category": "TECHNIQUE", "mandatory": False, "importance": 2},
        {"text": "Scripting Bash", "category": "TECHNIQUE", "mandatory": False, "importance": 1},
        {"text": "Bac+5 en informatique", "category": "DIPLOME", "mandatory": True, "importance": 3},
        {"text": "Esprit d'équipe", "category": "COMPORTEMENTALE", "mandatory": False, "importance": 1},
        {"text": "Terraform", "category": "TECHNIQUE", "mandatory": True, "importance": 2},
    ],
    "keywords": [
        {"term": "Java", "weight": 10, "mandatory": True},
        {"term": "SQL", "weight": 8, "mandatory": True},
        {"term": "Docker", "weight": 5, "mandatory": False},
        {"term": "Kubernetes", "weight": 5, "mandatory": False},
        {"term": "Bash", "weight": 3, "mandatory": False},
        {"term": "Terraform", "weight": 6, "mandatory": True},
    ],
}


def fake_vectors(requirements_close_to: dict[int, int], n_req: int, n_ev: int) -> list[list[float]]:
    """Vecteurs orthogonaux, sauf les paires (exigence → preuve) déclarées proches (similarité 0,6)."""
    size = n_req + n_ev
    vectors = [[1.0 if j == i else 0.0 for j in range(size)] for i in range(size)]
    for req, ev in requirements_close_to.items():
        vectors[n_req + ev] = [0.0] * size
        vectors[n_req + ev][n_req + ev] = 0.8
        vectors[n_req + ev][req] = 0.6
    return vectors


def run_compute(close: dict[int, int] | None = None) -> dict:
    evidence = profile_evidence(PROFILE)
    ev_index = {e["text"]: i for i, e in enumerate(evidence)}
    pairs = {req: ev_index[text] for req, text in (close or {}).items()}
    vectors = fake_vectors(pairs, len(ANALYSIS["requirements"]), len(evidence))
    return compute(PROFILE, ANALYSIS, evidence, vectors)


def by_requirement(result: dict) -> dict:
    return {m["requirement"]: m for m in result["matrix"]}


def test_levels_follow_explicit_rules() -> None:
    rows = by_requirement(run_compute({2: "PowerShell"}))
    assert rows["Maîtrise de Java et de SQL"]["level"] == "EXACT"
    assert {e["id"] for e in rows["Maîtrise de Java et de SQL"]["evidence"]} == {"x1", "s1"}
    assert rows["Docker et Kubernetes"]["level"] == "PARTIEL"
    assert rows["Docker et Kubernetes"]["found"] == ["Docker"]
    assert rows["Bac+5 en informatique"]["level"] == "EXACT"
    assert rows["Esprit d'équipe"]["level"] == "INCONNU"
    assert rows["Terraform"]["level"] == "ABSENT"


def test_semantic_closeness_is_only_an_indirect_lead_never_a_proof() -> None:
    bash = by_requirement(run_compute({2: "PowerShell"}))["Scripting Bash"]
    assert bash["level"] == "INDIRECT", "PowerShell proche de Bash : piste, pas compétence acquise"
    assert bash["method"] == "sens" and bash["similarity"] >= 0.5
    assert by_requirement(run_compute())["Scripting Bash"]["level"] == "ABSENT"


def test_scores_are_computed_from_the_matrix_with_published_weights() -> None:
    result = run_compute({2: "PowerShell"})
    scores = result["scores"]
    # Couverture : poids = importance × 2 si obligatoire ; EXACT 1, PARTIEL 0,6, INDIRECT 0,25, ABSENT 0 ; INCONNU exclu.
    expected = round(100 * (6 * 1 + 2 * 0.6 + 1 * 0.25 + 6 * 1 + 4 * 0) / (6 + 2 + 1 + 6 + 4))
    assert scores["requirementCoverage"] == expected
    assert scores["keywordCoverage"] == round(100 * (10 + 8 + 5) / 37)
    assert scores["conditions"] == 100
    assert scores["fit"] == round(0.6 * expected + 0.3 * scores["keywordCoverage"] + 0.1 * 100)
    assert scores["levels"] == {"EXACT": 2, "PARTIEL": 1, "INDIRECT": 1, "ABSENT": 1, "INCONNU": 1}
    assert result["blocking"] == [], "une compétence absente ne bloque pas : elle est libre"
    assert "Terraform" in result["toAdd"] and "Scripting Bash" in result["toAdd"]
    assert result["priority"] == ("HAUTE" if scores["fit"] >= 65 else "MOYENNE")
    assert "Terraform" in result["summary"]["missingKeywords"]


def test_degree_levels_and_conditions() -> None:
    assert degree_match("Bac+3 à Bac+5", PROFILE)["level"] == "EXACT"
    assert degree_match("Doctorat en informatique", PROFILE)["level"] == "ABSENT"
    assert degree_match("Esprit curieux", PROFILE) is None
    late = compute(
        PROFILE, {**ANALYSIS, "startDate": "2028-03", "location": "Lyon"}, profile_evidence(PROFILE), []
    )
    statuses = {c["key"]: c["status"] for c in late["conditions"]}
    assert statuses["start"] == "INCOMPATIBLE"
    assert statuses["location"] == "A_VERIFIER"
    assert "Date de début" in late["blocking"]
    doctorate = {
        **ANALYSIS,
        "requirements": [{"text": "Doctorat", "category": "DIPLOME", "mandatory": True, "importance": 3}],
    }
    assert compute(PROFILE, doctorate, profile_evidence(PROFILE), [])["blocking"] == ["Doctorat"], (
        "diplôme : fait verrouillé"
    )


def test_priority_rules() -> None:
    assert priority(80, []) == "HAUTE"
    assert priority(50, []) == "MOYENNE"
    assert priority(80, ["Terraform"]) == "MOYENNE"
    assert priority(30, []) == "BASSE"


def test_pipeline_embeds_requirements_and_profile_in_one_call(mock, settings, backend, ollama) -> None:
    task = leased_task("match.compute", {"offerId": "o1", "profile": PROFILE, "analysis": ANALYSIS})
    mock.get(f"{BACKEND}/internal/model-routes").respond(
        json=[{"role": "embeddings", "model": "embeddinggemma"}]
    )
    mock.get(f"{OLLAMA}/api/tags").respond(
        json={
            "models": [{"name": "embeddinggemma:latest", "digest": "abc", "size": 600_000_000, "details": {}}]
        }
    )
    mock.post(f"{BACKEND}/internal/ai-tasks/lease").respond(200, json=task)
    n = len(ANALYSIS["requirements"]) + len(profile_evidence(PROFILE))
    embed = mock.post(f"{OLLAMA}/api/embed").respond(
        json={"embeddings": [[1.0 if j == i else 0.0 for j in range(n)] for i in range(n)]}
    )
    complete = mock.post(f"{BACKEND}/internal/ai-tasks/{task['id']}/complete").respond(204)

    make_worker(settings, backend, ollama).run_once()

    assert embed.call_count == 1
    sent = body(complete)
    assert sent["result"]["scores"]["fit"] is not None
    assert sent["run"]["promptVersion"] == "match.v2"
