package dev.acip.aitasks.application;

import java.util.UUID;

public class AiTaskNotFoundException extends RuntimeException {

	public AiTaskNotFoundException(UUID taskId) {
		super("Tâche introuvable : " + taskId);
	}
}
