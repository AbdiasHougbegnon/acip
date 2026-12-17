package dev.acip.aitasks.api;

import java.util.UUID;

import dev.acip.aitasks.api.WorkerContracts.CompleteRequest;
import dev.acip.aitasks.api.WorkerContracts.FailRequest;
import dev.acip.aitasks.api.WorkerContracts.FailResponse;
import dev.acip.aitasks.api.WorkerContracts.HeartbeatRequest;
import dev.acip.aitasks.api.WorkerContracts.LeaseRequest;
import dev.acip.aitasks.api.WorkerContracts.LeasedTask;
import dev.acip.aitasks.api.WorkerContracts.ReleaseRequest;
import dev.acip.aitasks.application.AiTaskService;
import jakarta.validation.Valid;

import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** API du worker IA : il tire les tâches, prolonge son bail et rend ses résultats. Protégée par jeton. */
@RestController
@RequestMapping("/internal/ai-tasks")
class InternalAiTaskController {

	private final AiTaskService tasks;

	InternalAiTaskController(AiTaskService tasks) {
		this.tasks = tasks;
	}

	/** 200 avec la tâche, ou 204 s'il n'y a rien à faire. */
	@PostMapping("/lease")
	ResponseEntity<LeasedTask> lease(@Valid @RequestBody LeaseRequest request) {
		return this.tasks.lease(request.workerId(), request.types())
			.map(task -> ResponseEntity.ok(new LeasedTask(task.id(), task.type(), this.tasks.readJson(task.payloadJson()),
					task.priority(), task.attempts(), task.maxAttempts(), task.leaseToken(), task.leaseExpiresAt())))
			.orElseGet(() -> ResponseEntity.noContent().build());
	}

	@PostMapping("/{id}/heartbeat")
	ResponseEntity<Void> heartbeat(@PathVariable UUID id, @Valid @RequestBody HeartbeatRequest request) {
		this.tasks.heartbeat(id, request.leaseToken());
		return ResponseEntity.noContent().build();
	}

	@PostMapping("/{id}/complete")
	ResponseEntity<Void> complete(@PathVariable UUID id, @Valid @RequestBody CompleteRequest request) {
		this.tasks.complete(id, request.leaseToken(), request.result(), request.run().toDomain());
		return ResponseEntity.noContent().build();
	}

	@PostMapping("/{id}/fail")
	FailResponse fail(@PathVariable UUID id, @Valid @RequestBody FailRequest request) {
		return new FailResponse(this.tasks.fail(id, request.leaseToken(), request.error(), request.retryable(),
				request.run() == null ? null : request.run().toDomain()));
	}

	@PostMapping("/{id}/release")
	ResponseEntity<Void> release(@PathVariable UUID id, @Valid @RequestBody ReleaseRequest request) {
		this.tasks.release(id, request.leaseToken(), request.delaySeconds(), request.reason());
		return ResponseEntity.noContent().build();
	}
}
