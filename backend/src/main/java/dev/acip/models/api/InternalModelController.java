package dev.acip.models.api;

import java.util.List;

import dev.acip.models.application.ModelService;
import dev.acip.models.domain.ModelRecords.ModelBenchmarkResult;
import dev.acip.models.domain.ModelRecords.ModelInventoryItem;
import dev.acip.models.domain.ModelRecords.ModelRoute;

import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** Ce que le worker lit (routage) et pousse (inventaire Ollama, mesures). */
@RestController
@RequestMapping("/internal")
class InternalModelController {

	private final ModelService models;

	InternalModelController(ModelService models) {
		this.models = models;
	}

	@GetMapping("/model-routes")
	List<ModelRoute> routes() {
		return this.models.routes();
	}

	@PutMapping("/models/inventory")
	ResponseEntity<Void> inventory(@RequestBody List<ModelInventoryItem> items) {
		this.models.replaceInventory(items);
		return ResponseEntity.noContent().build();
	}

	@PostMapping("/model-benchmarks")
	ResponseEntity<Void> benchmarks(@RequestBody List<ModelBenchmarkResult> results) {
		this.models.recordBenchmarks(results);
		return ResponseEntity.noContent().build();
	}
}
