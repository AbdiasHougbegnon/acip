package dev.acip.models.api;

import java.net.URI;
import java.util.List;
import java.util.Map;

import dev.acip.aitasks.domain.AiTask;
import dev.acip.models.application.ModelService;
import dev.acip.models.domain.ModelRecords.ModelInventoryItem;
import dev.acip.models.domain.ModelRecords.ModelRoute;
import dev.acip.models.domain.ModelRecords.StoredBenchmark;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;

import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** Écran « Modèles » de l'interface (I3) : routage, modèles installés, mesures, lancement du banc d'essai. */
@RestController
@RequestMapping("/api/v1/settings/models")
class ModelSettingsController {

	private final ModelService models;

	ModelSettingsController(ModelService models) {
		this.models = models;
	}

	@GetMapping
	ModelSettings settings() {
		return new ModelSettings(this.models.routes(), this.models.inventory(), this.models.missingModels());
	}

	@PutMapping("/{role}")
	ResponseEntity<Void> updateRoute(@PathVariable String role, @Valid @RequestBody RouteUpdate update) {
		this.models.updateRoute(new ModelRoute(role, update.model(), update.options()));
		return ResponseEntity.noContent().build();
	}

	@GetMapping("/benchmarks")
	List<StoredBenchmark> benchmarks() {
		return this.models.latestBenchmarks();
	}

	@PostMapping("/benchmark")
	ResponseEntity<Map<String, Object>> runBenchmark(@RequestBody(required = false) Map<String, Object> options) {
		AiTask task = this.models.requestBenchmark(options == null ? Map.of() : options);
		return ResponseEntity.accepted()
			.location(URI.create("/api/v1/ai-tasks/" + task.id()))
			.body(Map.of("taskId", task.id()));
	}

	record ModelSettings(List<ModelRoute> routes, List<ModelInventoryItem> inventory, List<String> missingModels) {
	}

	record RouteUpdate(@NotBlank String model, Map<String, Object> options) {
	}
}
