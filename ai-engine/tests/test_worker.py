"""Comportement du worker face aux cas qui comptent : succès, JSON invalide, mémoire, Ollama arrêté, bail perdu."""

import json

import httpx
import respx
from conftest import BACKEND, GB, OLLAMA, chat_stream, leased_task

from acip_ai.pipelines import PIPELINES
from acip_ai.resources import InsufficientMemory, MemoryGuard
from acip_ai.worker import Worker, build_inventory


def make_worker(settings, backend, ollama, free_bytes: int = 12 * GB) -> Worker:
    guard = MemoryGuard(ollama, 1.5, available_bytes=lambda: free_bytes)
    return Worker(settings, backend, ollama, PIPELINES, guard, sleep=lambda _: None)


def body(route: respx.Route) -> dict:
    return json.loads(route.calls.last.request.content)


def test_ping_task_runs_and_reports_its_result(mock, settings, backend, ollama) -> None:
    task = leased_task()
    mock.post(f"{BACKEND}/internal/ai-tasks/lease").respond(200, json=task)
    mock.post(f"{OLLAMA}/api/chat").mock(return_value=chat_stream('{"answer": "READY"}'))
    complete = mock.post(f"{BACKEND}/internal/ai-tasks/{task['id']}/complete").respond(204)

    assert make_worker(settings, backend, ollama).run_once() is True

    sent = body(complete)
    assert sent["leaseToken"] == task["leaseToken"]
    assert sent["result"] == {"answer": "READY", "role": "extraction", "model": "qwen3.5"}
    assert sent["run"]["model"] == "qwen3.5"
    assert sent["run"]["promptVersion"] == "ping.v1"
    assert sent["run"]["outputTokens"] == 10


def test_invalid_json_is_retried_with_feedback_then_accepted(mock, settings, backend, ollama) -> None:
    task = leased_task()
    mock.post(f"{BACKEND}/internal/ai-tasks/lease").respond(200, json=task)
    chat = mock.post(f"{OLLAMA}/api/chat")
    chat.side_effect = [chat_stream("pas du JSON"), chat_stream('{"answer": "READY"}')]
    complete = mock.post(f"{BACKEND}/internal/ai-tasks/{task['id']}/complete").respond(204)

    make_worker(settings, backend, ollama).run_once()

    assert complete.called
    second = json.loads(chat.calls[1].request.content)
    assert "schéma JSON" in second["messages"][-1]["content"]
    assert second["think"] is False
    assert second["format"]["properties"]["answer"]["type"] == "string"


def test_persistently_invalid_json_fails_the_attempt_as_retryable(mock, settings, backend, ollama) -> None:
    task = leased_task()
    mock.post(f"{BACKEND}/internal/ai-tasks/lease").respond(200, json=task)
    mock.post(f"{OLLAMA}/api/chat").mock(side_effect=lambda _: chat_stream("toujours pas"))
    fail = mock.post(f"{BACKEND}/internal/ai-tasks/{task['id']}/fail").respond(
        200, json={"status": "PENDING"}
    )

    make_worker(settings, backend, ollama).run_once()

    assert body(fail)["retryable"] is True
    assert "après 3 essais" in body(fail)["error"]


def test_task_is_released_without_cost_when_memory_is_short(mock, settings, backend, ollama) -> None:
    task = leased_task()
    mock.post(f"{BACKEND}/internal/ai-tasks/lease").respond(200, json=task)
    chat = mock.post(f"{OLLAMA}/api/chat")
    release = mock.post(f"{BACKEND}/internal/ai-tasks/{task['id']}/release").respond(204)

    make_worker(settings, backend, ollama, free_bytes=3 * GB).run_once()

    assert not chat.called
    assert body(release)["delaySeconds"] == 300
    assert "Mémoire insuffisante" in body(release)["reason"]


def test_the_ai_lane_never_takes_submissions_and_the_submit_lane_takes_nothing_else(
    mock, settings, backend, ollama
) -> None:
    guard = MemoryGuard(ollama, 1.5, available_bytes=lambda: 12 * GB)
    ai = Worker(settings, backend, ollama, PIPELINES, guard, sleep=lambda _: None)
    submit = Worker(settings, backend, ollama, PIPELINES, guard, sleep=lambda _: None, lane="submit")

    assert not {"application.submit", "offer.fetch"} & set(ai.types) and "cv.generate" in ai.types
    assert submit.types == ["application.submit", "offer.fetch"]
    assert submit.worker_id != ai.worker_id


def test_a_submission_does_not_wait_for_ollama(mock, settings, backend, ollama) -> None:
    """L'envoi dans Chrome n'utilise aucun modèle : Ollama arrêté ou occupé ne le retarde pas."""
    mock.get(f"{OLLAMA}/api/version").mock(side_effect=httpx.ConnectError("refusé"))
    lease = mock.post(f"{BACKEND}/internal/ai-tasks/lease").respond(204)
    guard = MemoryGuard(ollama, 1.5, available_bytes=lambda: 12 * GB)
    submit = Worker(settings, backend, ollama, PIPELINES, guard, sleep=lambda _: None, lane="submit")

    assert submit.run_once() is False
    assert lease.called
    assert body(lease)["types"] == ["application.submit", "offer.fetch"]


def test_no_task_is_taken_while_ollama_is_down(mock, settings, backend, ollama) -> None:
    mock.get(f"{OLLAMA}/api/version").mock(side_effect=httpx.ConnectError("refusé"))
    lease = mock.post(f"{BACKEND}/internal/ai-tasks/lease")

    assert make_worker(settings, backend, ollama).run_once() is False
    assert not lease.called


def test_unknown_role_goes_straight_to_the_failure_queue(mock, settings, backend, ollama) -> None:
    task = leased_task(payload={"role": "inexistant"})
    mock.post(f"{BACKEND}/internal/ai-tasks/lease").respond(200, json=task)
    fail = mock.post(f"{BACKEND}/internal/ai-tasks/{task['id']}/fail").respond(200, json={"status": "DEAD"})

    make_worker(settings, backend, ollama).run_once()

    assert body(fail)["retryable"] is False


def test_rejected_late_result_does_not_crash_the_worker(mock, settings, backend, ollama) -> None:
    task = leased_task()
    mock.post(f"{BACKEND}/internal/ai-tasks/lease").respond(200, json=task)
    mock.post(f"{OLLAMA}/api/chat").mock(return_value=chat_stream('{"answer": "READY"}'))
    mock.post(f"{BACKEND}/internal/ai-tasks/{task['id']}/complete").respond(409)

    assert make_worker(settings, backend, ollama).run_once() is True


def test_inventory_includes_capabilities_and_context_length(mock, ollama) -> None:
    items = build_inventory(ollama)

    qwen = next(i for i in items if i.name == "qwen3.5:latest")
    assert qwen.capabilities == ["completion", "tools"]
    assert qwen.context_length == 262144
    assert qwen.size_bytes == 6 * GB


def test_memory_guard_counts_memory_freed_by_unloading_the_current_model(mock, ollama) -> None:
    mock.get(f"{OLLAMA}/api/ps").respond(json={"models": [{"name": "llama3.2:latest", "size": 3 * GB}]})
    guard = MemoryGuard(ollama, 1.5, available_bytes=lambda: 5 * GB)

    guard.check("qwen3.5")  # 5 Go libres + 3 Go libérés >= 6 Go + 1,5 Go de marge
    guard.check("llama3.2")  # déjà chargé

    tight = MemoryGuard(ollama, 1.5, available_bytes=lambda: 4 * GB)
    try:
        tight.check("qwen3.5")
    except InsufficientMemory as exc:
        assert "7.5 Go nécessaires" in str(exc)
    else:
        raise AssertionError("InsufficientMemory attendu")


def test_memory_guard_prefers_the_measured_footprint_and_persists_it(mock, ollama, tmp_path) -> None:
    from acip_ai.resources import ObservedMemory

    store = tmp_path / "model-memory.json"
    mock.get(f"{OLLAMA}/api/ps").respond(json={"models": [{"name": "qwen3.5:latest", "size": int(4.6 * GB)}]})
    MemoryGuard(ollama, 1.5, available_bytes=lambda: 0, observed=ObservedMemory(store)).note_loaded()

    mock.get(f"{OLLAMA}/api/ps").respond(json={"models": []})
    guard = MemoryGuard(ollama, 1.5, available_bytes=lambda: int(6.5 * GB), observed=ObservedMemory(store))
    guard.check(
        "qwen3.5"
    )  # 4,6 Go mesurés + 1,5 Go de marge <= 6,5 Go libres (6 Go sur disque n'auraient pas suffi)
    assert "qwen3.5:latest" in store.read_text(encoding="utf-8")


def test_remote_ollama_guard_uses_the_declared_capacity_not_this_pc(mock, ollama) -> None:
    from acip_ai.cli import _guard
    from acip_ai.config import Settings

    remote = Settings(ollama_url=OLLAMA, ollama_remote_memory_gb=24, memory_margin_gb=1, _env_file=None)
    _guard(ollama, remote).check(
        "qwen3.5"
    )  # 6 Go demandés, 24 Go déclarés : accepté quelle que soit la RAM du PC
    small = Settings(ollama_url=OLLAMA, ollama_remote_memory_gb=4, memory_margin_gb=1, _env_file=None)
    try:
        _guard(ollama, small).check("qwen3.5")
        raise AssertionError("4 Go déclarés ne suffisent pas pour 6 Go")
    except InsufficientMemory:
        pass
