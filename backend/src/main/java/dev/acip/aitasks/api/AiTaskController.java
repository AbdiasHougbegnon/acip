package dev.acip.aitasks.api;

import java.net.URI;
import java.time.Instant;
import java.util.Map;
import java.util.UUID;

import dev.acip.aitasks.application.AiTaskService;
import dev.acip.aitasks.application.AiTaskService.EnqueueResult;
import dev.acip.aitasks.domain.AiTask;
import dev.acip.aitasks.domain.AiTaskStatus;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** API publique de la file : mettre une tâche en file et suivre son état. */
@RestController
@RequestMapping("/api/v1/ai-tasks")
class AiTaskController {

	private final AiTaskService tasks;

	AiTaskController(AiTaskService tasks) {
		this.tasks = tasks;
	}

	/** 201 si la tâche est créée, 200 si la clé d'idempotence existait déjà. */
	@PostMapping
	ResponseEntity<AiTaskView> enqueue(@Valid @RequestBody EnqueueRequest request) {
		EnqueueResult result = this.tasks.enqueue(request.type(), request.payload(), request.priority(),
				request.idempotencyKey());
		AiTaskView view = view(result.task());
		return result.created() ? ResponseEntity.created(URI.create("/api/v1/ai-tasks/" + view.id())).body(view)
				: ResponseEntity.ok(view);
	}

	@GetMapping("/{id}")
	AiTaskView get(@PathVariable UUID id) {
		return view(this.tasks.get(id));
	}

	private AiTaskView view(AiTask task) {
		return new AiTaskView(task.id(), task.type(), task.status(), task.priority(), task.attempts(),
				task.maxAttempts(), this.tasks.readJson(task.payloadJson()), this.tasks.readJson(task.resultJson()),
				task.lastError(), task.createdAt(), task.completedAt());
	}

	record EnqueueRequest(@NotBlank @Size(max = 100) String type, Map<String, Object> payload, int priority,
			@Size(max = 200) String idempotencyKey) {
	}

	record AiTaskView(UUID id, String type, AiTaskStatus status, int priority, int attempts, int maxAttempts,
			Map<String, Object> payload, Map<String, Object> result, String lastError, Instant createdAt,
			Instant completedAt) {
	}
}
