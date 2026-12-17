package dev.acip.models.domain;

import java.time.Instant;
import java.util.List;
import java.util.Map;

/** Données du gestionnaire de modèles : routage, inventaire Ollama, mesures du banc d'essai. */
public final class ModelRecords {

	private ModelRecords() {
	}

	public record ModelRoute(String role, String model, Map<String, Object> options) {
	}

	public record ModelInventoryItem(String name, String digest, long sizeBytes, String parameterSize,
			String quantization, String family, List<String> capabilities, Integer contextLength, boolean loaded) {
	}

	public record ModelBenchmarkResult(String model, String modelDigest, String role, String promptVersion,
			Double outputTokensPerSecond, Double promptTokensPerSecond, Long ttftMs, Long loadMs, long totalMs,
			Boolean jsonValid, boolean passed, String notes, Map<String, Object> machine) {
	}

	public record StoredBenchmark(ModelBenchmarkResult result, Instant measuredAt) {
	}

	/** Nom canonique d'un modèle Ollama : « qwen3.5 » et « qwen3.5:latest » désignent le même. */
	public static String canonicalName(String name) {
		return name.contains(":") ? name : name + ":latest";
	}
}
