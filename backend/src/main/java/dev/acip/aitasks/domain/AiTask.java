package dev.acip.aitasks.domain;

import java.time.Instant;
import java.util.UUID;

/** Une tâche IA telle qu'enregistrée dans la table ai_task. Les JSON restent sous forme de texte. */
public record AiTask(
		UUID id,
		String type,
		AiTaskStatus status,
		int priority,
		String idempotencyKey,
		String payloadJson,
		String resultJson,
		int attempts,
		int maxAttempts,
		String leaseOwner,
		UUID leaseToken,
		Instant leaseExpiresAt,
		Instant availableAt,
		String lastError,
		Instant createdAt,
		Instant completedAt) {
}
