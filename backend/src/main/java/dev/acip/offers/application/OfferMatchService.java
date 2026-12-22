package dev.acip.offers.application;

import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import dev.acip.aitasks.application.AiTaskService;
import dev.acip.aitasks.domain.AiTask;
import dev.acip.aitasks.domain.AiTaskStatus;
import dev.acip.offers.domain.JobOffer;
import dev.acip.profile.application.ProfileService;
import dev.acip.profile.application.ProfileService.VersionedProfile;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;

/**
 * Correspondance profil/offre (tâche {@code match.compute} du worker). Elle est recalculée d'elle-même quand le
 * profil enregistré ou l'analyse de l'offre change : l'utilisateur ne voit jamais un score périmé sans le savoir.
 */
@Service
public class OfferMatchService {

	public static final String TASK_TYPE = "match.compute";

	private final JdbcClient jdbc;

	private final AiTaskService tasks;

	private final ProfileService profiles;

	private final JsonMapper json;

	public OfferMatchService(JdbcClient jdbc, AiTaskService tasks, ProfileService profiles, JsonMapper json) {
		this.jdbc = jdbc;
		this.tasks = tasks;
		this.profiles = profiles;
		this.json = json;
	}

	/** État visible par l'interface. result est le JSON produit par le worker (matrice, scores, priorité). */
	public record Match(String status, Integer fit, String priority, boolean stale, JsonNode result, String error) {
	}

	private record Row(int profileVersion, UUID analysisTaskId, String status, UUID taskId, String result, Integer fit,
			String priority, String error) {
	}

	/** Renvoie la correspondance à jour pour une offre analysée, en lançant le calcul s'il manque ou s'il a vieilli. */
	/** Avant les analyses (5) : la comparaison dure quelques secondes, et une bonne offre n'attend pas toute la file. */
	private static final int PRIORITY = 6;

	public Optional<Match> forOffer(JobOffer offer) {
		if (offer.status() != JobOffer.Status.ANALYZED || offer.analysisJson() == null) {
			return Optional.empty();
		}
		VersionedProfile profile = this.profiles.get();
		if (profile.version() == 0) {
			return Optional.of(new Match("NO_PROFILE", null, null, false, null,
					"Enregistre d'abord ton profil pour comparer tes compétences à cette offre."));
		}
		Row row = find(offer.id()).map(r -> sync(offer.id(), r)).orElse(null);
		boolean current = row != null && row.profileVersion() == profile.version()
				&& row.analysisTaskId().equals(offer.analysisTaskId());
		if (!current) {
			// Le résultat précédent reste affiché pendant le nouveau calcul, marqué « en cours ».
			enqueue(offer, profile);
			row = find(offer.id()).orElseThrow();
		}
		JsonNode result = row.result() == null ? null : this.json.readTree(row.result());
		return Optional.of(new Match(row.status(), row.fit(), row.priority(), !current && row.result() != null, result,
				row.error()));
	}

	private void enqueue(JobOffer offer, VersionedProfile profile) {
		Map<String, Object> payload = Map.of("offerId", offer.id().toString(), "profile",
				this.json.convertValue(profile.data(), Map.class), "analysis",
				this.json.readValue(offer.analysisJson(), Map.class));
		AiTask task = this.tasks
			.enqueue(TASK_TYPE, payload, PRIORITY, "match-" + offer.id() + "-p" + profile.version() + "-a" + offer.analysisTaskId())
			.task();
		this.jdbc.sql("""
				INSERT INTO offer_match (offer_id, profile_version, analysis_task_id, status, task_id)
				VALUES (:offer, :version, :analysis, 'COMPUTING', :task)
				ON CONFLICT (offer_id) DO UPDATE SET profile_version = :version, analysis_task_id = :analysis,
				    status = 'COMPUTING', task_id = :task, error = NULL, updated_at = now()""")
			.param("offer", offer.id())
			.param("version", profile.version())
			.param("analysis", offer.analysisTaskId())
			.param("task", task.id())
			.update();
	}

	/** Efface la copie du profil portée par la tâche de calcul d'une offre (avant suppression de l'offre). */
	public void scrub(UUID offerId) {
		find(offerId).map(Row::taskId)
			.ifPresent(task -> this.tasks.cancelAndScrub(task, "Annulée : offre supprimée"));
	}

	private Row sync(UUID offerId, Row row) {
		if (!"COMPUTING".equals(row.status()) || row.taskId() == null) {
			return row;
		}
		AiTask task = this.tasks.get(row.taskId());
		if (task.status() == AiTaskStatus.DONE) {
			JsonNode result = this.json.readTree(task.resultJson());
			JsonNode fit = result.path("scores").path("fit");
			this.jdbc.sql("""
					UPDATE offer_match SET status = 'DONE', result = CAST(:result AS jsonb), fit = :fit, priority = :priority,
					    updated_at = now() WHERE offer_id = :offer AND task_id = :task""")
				.param("result", task.resultJson())
				.param("fit", fit.isNumber() ? fit.asInt() : null)
				.param("priority", result.path("priority").asString(null))
				.param("offer", offerId)
				.param("task", task.id())
				.update();
			// Le résultat est recopié : la copie du profil portée par la tâche n'a plus de raison d'exister.
			this.tasks.cancelAndScrub(task.id(), null);
		}
		else if (task.status() == AiTaskStatus.DEAD) {
			this.jdbc.sql("UPDATE offer_match SET status = 'FAILED', error = :error, updated_at = now() WHERE offer_id = :offer AND task_id = :task")
				.param("error", "Le calcul a échoué : " + task.lastError())
				.param("offer", offerId)
				.param("task", task.id())
				.update();
		}
		else {
			return row;
		}
		return find(offerId).orElseThrow();
	}

	private Optional<Row> find(UUID offerId) {
		return this.jdbc.sql("""
				SELECT profile_version, analysis_task_id, status, task_id, result::text AS result, fit, priority, error
				FROM offer_match WHERE offer_id = :offer""")
			.param("offer", offerId)
			.query((rs, i) -> new Row(rs.getInt("profile_version"), rs.getObject("analysis_task_id", UUID.class),
					rs.getString("status"), rs.getObject("task_id", UUID.class), rs.getString("result"),
					(Integer) rs.getObject("fit"), rs.getString("priority"), rs.getString("error")))
			.optional();
	}
}
