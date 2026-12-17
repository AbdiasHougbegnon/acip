package dev.acip.aitasks.application;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * Remet en file les tâches dont le worker a disparu (bail expiré). S'exécute aussi peu après le démarrage :
 * une machine éteinte en pleine génération reprend donc ses tâches au redémarrage.
 */
@Component
class LeaseReaper {

	private static final Logger log = LoggerFactory.getLogger(LeaseReaper.class);

	private final AiTaskService tasks;

	LeaseReaper(AiTaskService tasks) {
		this.tasks = tasks;
	}

	@Scheduled(initialDelay = 5_000, fixedDelayString = "${acip.ai-tasks.reaper-interval-ms:30000}")
	void reap() {
		int reaped = this.tasks.reapExpiredLeases();
		if (reaped > 0) {
			log.warn("{} tâche(s) IA remise(s) en file après expiration du bail", reaped);
		}
	}
}
