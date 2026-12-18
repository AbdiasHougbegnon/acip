package dev.acip.discovery;

import java.util.List;
import java.util.UUID;

import dev.acip.cv.application.CvService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

/**
 * Pilote automatique : chaque offre analysée et jugée pertinente reçoit un dossier (CV, lettre, tests ATS), sans
 * intervention. Un dossier à la fois, le plus pertinent d'abord : le portable ne fait tourner qu'un modèle à la
 * fois, et les ressources vont d'abord aux meilleures offres. Rien n'est envoyé : l'envoi attend l'approbation.
 */
@Service
public class AutopilotService {

	private static final Logger log = LoggerFactory.getLogger(AutopilotService.class);

	private final JdbcClient jdbc;

	private final CvService cvs;

	private final boolean enabled;

	private final List<String> priorities;

	public AutopilotService(JdbcClient jdbc, CvService cvs, @Value("${acip.autopilot.enabled:true}") boolean enabled,
			@Value("${acip.autopilot.priorities:HAUTE,MOYENNE}") List<String> priorities) {
		this.jdbc = jdbc;
		this.cvs = cvs;
		this.enabled = enabled;
		this.priorities = priorities;
	}

	@Scheduled(fixedDelayString = "${acip.autopilot.interval-ms:60000}", initialDelayString = "${acip.autopilot.initial-delay-ms:60000}")
	public void tick() {
		if (this.enabled) {
			next().ifPresent(this::start);
		}
	}

	/** L'offre pertinente la mieux classée sans dossier, si aucun dossier n'est déjà en cours. */
	java.util.Optional<UUID> next() {
		return this.jdbc.sql("""
				SELECT o.id FROM job_offer o JOIN offer_match m ON m.offer_id = o.id
				WHERE o.status = 'ANALYZED' AND m.status = 'DONE' AND m.priority IN (:priorities)
				  AND NOT EXISTS (SELECT 1 FROM cv_version v WHERE v.offer_id = o.id AND NOT v.lab)
				  AND NOT EXISTS (SELECT 1 FROM cv_version v WHERE v.status IN ('GENERATING', 'EVALUATING', 'OPTIMIZING'))
				  AND EXISTS (SELECT 1 FROM profile)
				ORDER BY m.fit DESC NULLS LAST, o.created_at
				LIMIT 1""")
			.param("priorities", this.priorities)
			.query(UUID.class)
			.optional();
	}

	private void start(UUID offerId) {
		try {
			this.cvs.generate(offerId);
			log.info("Pilote automatique : dossier lancé pour l'offre {}", offerId);
		}
		catch (CvService.CvException ex) {
			log.info("Pilote automatique : offre {} pas encore prête ({})", offerId, ex.getMessage());
		}
	}
}
