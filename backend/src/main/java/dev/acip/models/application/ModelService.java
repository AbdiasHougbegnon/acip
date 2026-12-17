package dev.acip.models.application;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

import dev.acip.aitasks.application.AiTaskService;
import dev.acip.aitasks.domain.AiTask;
import dev.acip.models.domain.ModelRecords;
import dev.acip.models.domain.ModelRecords.ModelBenchmarkResult;
import dev.acip.models.domain.ModelRecords.ModelInventoryItem;
import dev.acip.models.domain.ModelRecords.ModelRoute;
import dev.acip.models.domain.ModelRecords.StoredBenchmark;
import dev.acip.models.infrastructure.JdbcModelStore;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Gestionnaire de modèles : le backend garde la configuration et les mesures ; le worker, seul à parler à Ollama,
 * lui pousse l'inventaire et les résultats du banc d'essai.
 */
@Service
public class ModelService {

	public static final String BENCHMARK_TASK_TYPE = "benchmark.run";

	private final JdbcModelStore store;

	private final AiTaskService tasks;

	public ModelService(JdbcModelStore store, AiTaskService tasks) {
		this.store = store;
		this.tasks = tasks;
	}

	public List<ModelRoute> routes() {
		return this.store.routes();
	}

	public void updateRoute(ModelRoute route) {
		this.store.upsertRoute(route);
	}

	@Transactional
	public void replaceInventory(List<ModelInventoryItem> items) {
		this.store.replaceInventory(items);
	}

	public List<ModelInventoryItem> inventory() {
		return this.store.inventory();
	}

	/** Rôles dont le modèle configuré n'est pas installé : à corriger avant que l'IA ne tourne. */
	public List<String> missingModels() {
		Set<String> installed = this.store.inventory()
			.stream()
			.map(item -> ModelRecords.canonicalName(item.name()))
			.collect(Collectors.toSet());
		return this.store.routes()
			.stream()
			.filter(route -> !installed.contains(ModelRecords.canonicalName(route.model())))
			.map(route -> route.role() + " → " + route.model())
			.toList();
	}

	@Transactional
	public void recordBenchmarks(List<ModelBenchmarkResult> results) {
		results.forEach(this.store::insertBenchmark);
	}

	public List<StoredBenchmark> latestBenchmarks() {
		return this.store.latestBenchmarks();
	}

	/** Demande un banc d'essai au worker. Chaque demande crée une nouvelle tâche. */
	public AiTask requestBenchmark(Map<String, Object> options) {
		return this.tasks.enqueue(BENCHMARK_TASK_TYPE, options, 10, "benchmark:" + UUID.randomUUID()).task();
	}
}
