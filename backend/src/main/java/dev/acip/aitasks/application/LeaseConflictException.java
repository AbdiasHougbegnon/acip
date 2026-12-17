package dev.acip.aitasks.application;

import java.util.UUID;

/**
 * Le bail présenté n'est plus valide : expiré, repris par un autre worker, ou tâche déjà terminée.
 * Le résultat est refusé pour garantir qu'une tâche n'est jamais enregistrée deux fois.
 */
public class LeaseConflictException extends RuntimeException {

	public LeaseConflictException(UUID taskId) {
		super("Bail invalide ou expiré pour la tâche " + taskId);
	}
}
