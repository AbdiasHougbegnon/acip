package dev.acip.aitasks.application;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import dev.acip.aitasks.domain.AiTask;
import dev.acip.aitasks.domain.AiTaskStatus;
import dev.acip.aitasks.domain.RunMetadata;
import dev.acip.aitasks.infrastructure.JdbcAiTaskStore;
import tools.jackson.databind.json.JsonMapper;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Cas d'usage de la file des tâches IA, côté backend et côté worker. */
@Service
public class AiTaskService {

	private final JdbcAiTaskStore store;

	private final AiTaskProperties properties;

	private final JsonMapper json;

	public AiTaskService(JdbcAiTaskStore store, AiTaskProperties properties, JsonMapper json) {
		this.store = store;
		this.properties = properties;
		this.json = json;
	}

	/**
	 * Met une tâche en file. Une même clé d'idempotence renvoie toujours la même tâche : rejouer une
	 * demande ne crée jamais de doublon.
	 */
	@Transactional
	public EnqueueResult enqueue(String type, Map<String, Object> payload, int priority, String idempotencyKey) {
		String key = (idempotencyKey == null || idempotencyKey.isBlank()) ? UUID.randomUUID().toString()
				: idempotencyKey;
		boolean created = this.store.insertIfAbsent(UUID.randomUUID(), type, priority, key,
				this.json.writeValueAsString(payload == null ? Map.of() : payload), this.properties.maxAttempts());
		AiTask task = this.store.findByIdempotencyKey(key).orElseThrow();
		return new EnqueueResult(task, created);
	}

	public AiTask get(UUID id) {
		return this.store.findById(id).orElseThrow(() -> new AiTaskNotFoundException(id));
	}

	public Optional<AiTask> lease(String workerId, List<String> types) {
		return this.store.lease(workerId, types, this.properties.leaseDuration());
	}

	public void heartbeat(UUID id, UUID leaseToken) {
		if (!this.store.heartbeat(id, leaseToken, this.properties.leaseDuration())) {
			throw new LeaseConflictException(id);
		}
	}

	@Transactional
	public void complete(UUID id, UUID leaseToken, Map<String, Object> result, RunMetadata run) {
		AiTask done = this.store.complete(id, leaseToken, this.json.writeValueAsString(result))
			.orElseThrow(() -> new LeaseConflictException(id));
		this.store.insertRun(done, "SUCCEEDED", run, null);
	}

	@Transactional
	public AiTaskStatus fail(UUID id, UUID leaseToken, String error, boolean retryable, RunMetadata run) {
		AiTask failed = this.store.fail(id, leaseToken, error, retryable)
			.orElseThrow(() -> new LeaseConflictException(id));
		this.store.insertRun(failed, "FAILED", run, error);
		return failed.status();
	}

	public void release(UUID id, UUID leaseToken, int delaySeconds, String reason) {
		if (!this.store.release(id, leaseToken, delaySeconds, reason)) {
			throw new LeaseConflictException(id);
		}
	}

	public void cancelAndScrub(UUID id, String reason) {
		this.store.cancelAndScrub(id, reason);
	}

	public int reapExpiredLeases() {
		return this.store.reapExpiredLeases();
	}

	@SuppressWarnings("unchecked")
	public Map<String, Object> readJson(String value) {
		return value == null ? null : this.json.readValue(value, Map.class);
	}

	public record EnqueueResult(AiTask task, boolean created) {
	}
}
