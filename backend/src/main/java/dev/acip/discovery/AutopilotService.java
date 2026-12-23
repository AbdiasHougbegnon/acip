package dev.acip.discovery;

import java.util.List;
import java.util.UUID;

import dev.acip.cv.application.CvService;
import dev.acip.offers.domain.ContractKind;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

/**
 * Pilote automatique : chaque offre analysée qui respecte les règles actives (contrats, entreprises, période, voir
 * {@link AutoRules}) reçoit un dossier (CV, lettre, tests ATS), sans intervention. Un dossier à la fois : stages et alternances d'abord, puis les emplois, et dans chaque groupe la meilleure adéquation. Rien
 * n'est envoyé : l'envoi attend l'approbation.
 */
@Service
public class AutopilotService {

	private static final Logger log = LoggerFactory.getLogger(AutopilotService.class);

	private final JdbcClient jdbc;

	private final CvService cvs;

	private final AutoRules rules;

	private final boolean enabled;

	private final List<String> priorities;

	public AutopilotService(JdbcClient jdbc, CvService cvs, AutoRules rules,
			@Value("${acip.autopilot.enabled:true}") boolean enabled,
			@Value("${acip.autopilot.priorities:HAUTE,MOYENNE,BASSE}") List<String> priorities) {
		this.jdbc = jdbc;
		this.cvs = cvs;
		this.rules = rules;
		this.enabled = enabled;
		this.priorities = priorities;
	}

	@Scheduled(fixedDelayString = "${acip.autopilot.interval-ms:60000}", initialDelayString = "${acip.autopilot.initial-delay-ms:60000}")
	public void tick() {
		if (this.enabled) {
			next().ifPresent(this::start);
		}
	}

	private record Candidate(UUID id, ContractKind contract, String company) {
	}

	/** La prochaine offre sans dossier, si aucun dossier n'est déjà en cours. Une page vide n'est pas une offre. */
	java.util.Optional<UUID> next() {
		AutoRules.Active today = this.rules.active(java.time.LocalDate.now());
		return this.jdbc.sql("""
				SELECT o.id, o.company, o.analysis->>'contractType' AS type, o.title, o.raw_text FROM job_offer o JOIN offer_match m ON m.offer_id = o.id
				WHERE o.status = 'ANALYZED' AND m.status = 'DONE' AND m.priority IN (:priorities)
				  AND NOT EXISTS (SELECT 1 FROM cv_version v WHERE v.offer_id = o.id AND NOT v.lab)
				  AND NOT EXISTS (SELECT 1 FROM cv_version v WHERE v.status IN ('GENERATING', 'EVALUATING', 'OPTIMIZING'))
				  AND EXISTS (SELECT 1 FROM profile)
				  AND NOT coalesce(o.analysis->'missions' = '[]' AND o.analysis->'requirements' = '[]', false)
				ORDER BY m.fit DESC NULLS LAST, o.created_at""")
			.param("priorities", this.priorities)
			.query((rs, i) -> new Candidate(rs.getObject("id", UUID.class),
					ContractKind.of(rs.getString("type"), rs.getString("title"), rs.getString("raw_text")),
					rs.getString("company")))
			.list()
			.stream()
			.filter(c -> today.allows(c.contract(), c.company()))
			.min(java.util.Comparator.comparing((Candidate c) -> c.contract().isJob()))
			.map(Candidate::id);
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
