package dev.acip.aitasks.domain;

import java.time.Instant;

/** Métadonnées d'exécution jointes par le worker (jamais par le modèle) : §34 du dossier. */
public record RunMetadata(
		String model,
		String modelDigest,
		String promptVersion,
		Instant startedAt,
		long durationMs,
		Integer promptTokens,
		Integer outputTokens) {
}
