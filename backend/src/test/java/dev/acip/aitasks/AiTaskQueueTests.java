package dev.acip.aitasks;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import dev.acip.TestcontainersConfiguration;
import dev.acip.aitasks.application.AiTaskService;
import dev.acip.aitasks.application.AiTaskService.EnqueueResult;
import dev.acip.aitasks.application.LeaseConflictException;
import dev.acip.aitasks.domain.AiTask;
import dev.acip.aitasks.domain.AiTaskStatus;
import dev.acip.aitasks.domain.RunMetadata;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.simple.JdbcClient;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** Garanties de la file : idempotence, exclusivitÃ© du bail, reprise aprÃ¨s panne, rÃ©essais bornÃ©s. */
@Import(TestcontainersConfiguration.class)
@SpringBootTest(properties = "acip.internal.token=test-token")
class AiTaskQueueTests {

	private static final List<String> TYPES = List.of("llm.ping");

	private static final RunMetadata RUN = new RunMetadata("qwen3.5", "56671c2ab938", "ping.v1", Instant.now(), 1200,
			40, 8);

	@Autowired
	AiTaskService tasks;

	@Autowired
	JdbcClient jdbc;

	@BeforeEach
	void emptyQueue() {
		this.jdbc.sql("DELETE FROM agent_run").update();
		this.jdbc.sql("DELETE FROM ai_task").update();
	}

	@Test
	void sameIdempotencyKeyNeverCreatesADuplicate() {
		EnqueueResult first = this.tasks.enqueue("llm.ping", Map.of("n", 1), 0, "offre-42:analyse");
		EnqueueResult second = this.tasks.enqueue("llm.ping", Map.of("n", 2), 0, "offre-42:analyse");

		assertThat(first.created()).isTrue();
		assertThat(second.created()).isFalse();
		assertThat(second.task().id()).isEqualTo(first.task().id());
		assertThat(count("SELECT count(*) FROM ai_task")).isEqualTo(1);
	}

	@Test
	void leaseServesHighestPriorityFirstAndOnlyRequestedTypes() {
		this.tasks.enqueue("embed", Map.of(), 100, "autre-type");
		UUID low = this.tasks.enqueue("llm.ping", Map.of(), 0, "basse").task().id();
		UUID high = this.tasks.enqueue("llm.ping", Map.of(), 5, "haute").task().id();

		assertThat(this.tasks.lease("w1", TYPES)).map(AiTask::id).contains(high);
		assertThat(this.tasks.lease("w1", TYPES)).map(AiTask::id).contains(low);
		assertThat(this.tasks.lease("w1", TYPES)).isEmpty();
	}

	@Test
	void concurrentWorkersNeverLeaseTheSameTask() throws Exception {
		for (int i = 0; i < 30; i++) {
			this.tasks.enqueue("llm.ping", Map.of("i", i), 0, "t" + i);
		}
		List<UUID> leased = Collections.synchronizedList(new ArrayList<>());
		try (ExecutorService pool = Executors.newFixedThreadPool(8)) {
			List<Future<?>> workers = new ArrayList<>();
			for (int w = 0; w < 8; w++) {
				String workerId = "w" + w;
				workers.add(pool.submit(() -> {
					Optional<AiTask> task;
					while ((task = this.tasks.lease(workerId, TYPES)).isPresent()) {
						leased.add(task.get().id());
					}
				}));
			}
			for (Future<?> worker : workers) {
				worker.get();
			}
		}
		assertThat(leased).hasSize(30);
		assertThat(new HashSet<>(leased)).hasSize(30);
	}

	@Test
	void completionWithAValidLeaseStoresResultAndRun() {
		this.tasks.enqueue("llm.ping", Map.of(), 0, "ok");
		AiTask task = this.tasks.lease("w1", TYPES).orElseThrow();

		this.tasks.complete(task.id(), task.leaseToken(), Map.of("answer", "READY"), RUN);

		AiTask done = this.tasks.get(task.id());
		assertThat(done.status()).isEqualTo(AiTaskStatus.DONE);
		assertThat(this.tasks.readJson(done.resultJson())).containsEntry("answer", "READY");
		assertThat(count("SELECT count(*) FROM agent_run WHERE status = 'SUCCEEDED' AND model = 'qwen3.5'"))
			.isEqualTo(1);
		assertThatThrownBy(() -> this.tasks.complete(task.id(), task.leaseToken(), Map.of(), RUN))
			.isInstanceOf(LeaseConflictException.class);
	}

	@Test
	void resultFromAnExpiredLeaseIsRejectedAndTheTaskIsRetried() {
		this.tasks.enqueue("llm.ping", Map.of(), 0, "panne");
		AiTask first = this.tasks.lease("w1", TYPES).orElseThrow();
		expireLease(first.id());

		assertThatThrownBy(() -> this.tasks.complete(first.id(), first.leaseToken(), Map.of(), RUN))
			.isInstanceOf(LeaseConflictException.class);
		assertThat(this.tasks.reapExpiredLeases()).isEqualTo(1);
		assertThat(this.tasks.get(first.id()).status()).isEqualTo(AiTaskStatus.PENDING);

		AiTask second = this.tasks.lease("w2", TYPES).orElseThrow();
		assertThat(second.id()).isEqualTo(first.id());
		assertThat(second.attempts()).isEqualTo(2);
		assertThatThrownBy(() -> this.tasks.complete(first.id(), first.leaseToken(), Map.of(), RUN))
			.isInstanceOf(LeaseConflictException.class);
		this.tasks.complete(second.id(), second.leaseToken(), Map.of("answer", "READY"), RUN);
		assertThat(this.tasks.get(first.id()).status()).isEqualTo(AiTaskStatus.DONE);
		assertThat(count("SELECT count(*) FROM agent_run WHERE status = 'FAILED'")).isEqualTo(1);
	}

	@Test
	void retryableFailureIsDelayedThenTheTaskGoesDeadAtMaxAttempts() {
		UUID id = this.tasks.enqueue("llm.ping", Map.of(), 0, "echec").task().id();
		this.jdbc.sql("UPDATE ai_task SET max_attempts = 2 WHERE id = :id").param("id", id).update();

		AiTask attempt1 = this.tasks.lease("w1", TYPES).orElseThrow();
		assertThat(this.tasks.fail(id, attempt1.leaseToken(), "JSON invalide", true, null))
			.isEqualTo(AiTaskStatus.PENDING);
		assertThat(this.tasks.get(id).availableAt()).isAfter(Instant.now().plusSeconds(50));
		assertThat(this.tasks.lease("w1", TYPES)).as("diffÃ©rÃ©e d'une minute").isEmpty();

		this.jdbc.sql("UPDATE ai_task SET available_at = now() WHERE id = :id").param("id", id).update();
		AiTask attempt2 = this.tasks.lease("w1", TYPES).orElseThrow();
		assertThat(this.tasks.fail(id, attempt2.leaseToken(), "JSON invalide", true, null))
			.isEqualTo(AiTaskStatus.DEAD);
		assertThat(this.tasks.get(id).lastError()).isEqualTo("JSON invalide");
	}

	@Test
	void nonRetryableFailureGoesDeadImmediately() {
		UUID id = this.tasks.enqueue("llm.ping", Map.of(), 0, "fatal").task().id();
		AiTask task = this.tasks.lease("w1", TYPES).orElseThrow();

		assertThat(this.tasks.fail(id, task.leaseToken(), "Type de tÃ¢che inconnu", false, null))
			.isEqualTo(AiTaskStatus.DEAD);
	}

	@Test
	void releaseReturnsTheTaskWithoutConsumingAnAttempt() {
		UUID id = this.tasks.enqueue("llm.ping", Map.of(), 0, "memoire").task().id();
		AiTask task = this.tasks.lease("w1", TYPES).orElseThrow();

		this.tasks.release(id, task.leaseToken(), 0, "MÃ©moire insuffisante pour charger qwen3.5");

		AiTask released = this.tasks.get(id);
		assertThat(released.status()).isEqualTo(AiTaskStatus.PENDING);
		assertThat(released.attempts()).isZero();
	}

	@Test
	void heartbeatExtendsAValidLeaseOnly() {
		UUID id = this.tasks.enqueue("llm.ping", Map.of(), 0, "longue").task().id();
		AiTask task = this.tasks.lease("w1", TYPES).orElseThrow();
		this.jdbc.sql("UPDATE ai_task SET lease_expires_at = now() + interval '5 seconds' WHERE id = :id")
			.param("id", id)
			.update();

		this.tasks.heartbeat(id, task.leaseToken());
		assertThat(this.tasks.get(id).leaseExpiresAt()).isAfter(Instant.now().plusSeconds(500));

		assertThatThrownBy(() -> this.tasks.heartbeat(id, UUID.randomUUID()))
			.isInstanceOf(LeaseConflictException.class);
	}

	private void expireLease(UUID id) {
		this.jdbc.sql("UPDATE ai_task SET lease_expires_at = now() - interval '1 second' WHERE id = :id")
			.param("id", id)
			.update();
	}

	private long count(String sql) {
		return this.jdbc.sql(sql).query(Long.class).single();
	}
}
