package dev.acip.aitasks.domain;

/** Cycle de vie d'une tâche IA dans la file. */
public enum AiTaskStatus {
	/** En attente d'un worker (éventuellement différée par available_at). */
	PENDING,
	/** Prise par un worker, sous bail. */
	LEASED,
	/** Résultat enregistré. */
	DONE,
	/** Abandonnée après trop d'échecs : visible dans la file des échecs. */
	DEAD
}
