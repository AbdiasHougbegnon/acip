package dev.acip.cv.application;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import dev.acip.aitasks.application.AiTaskService;
import dev.acip.aitasks.domain.AiTask;
import dev.acip.aitasks.domain.AiTaskStatus;
import dev.acip.offers.application.OfferMatchService;
import dev.acip.offers.application.OfferMatchService.Match;
import dev.acip.offers.application.OfferService;
import dev.acip.offers.domain.JobOffer;
import dev.acip.profile.application.ProfileService;
import dev.acip.profile.application.ProfileService.VersionedProfile;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Versions du CV d'une offre : génération par les Crews 2 et 3 du worker (tâche {@code cv.generate}), puis contenu
 * conservé tel quel. Une version dont un contrôle des faits est BLOQUANT est marquée BLOCKED : elle se lit, mais ne
 * pourra pas être envoyée.
 */
@Service
public class CvService {

	public static final String TASK_TYPE = "cv.generate";

	private final JdbcClient jdbc;

	private final AiTaskService tasks;

	private final OfferService offers;

	private final OfferMatchService matches;

	private final ProfileService profiles;

	private final JsonMapper json;

	public CvService(JdbcClient jdbc, AiTaskService tasks, OfferService offers, OfferMatchService matches,
			ProfileService profiles, JsonMapper json) {
		this.jdbc = jdbc;
		this.tasks = tasks;
		this.offers = offers;
		this.matches = matches;
		this.profiles = profiles;
		this.json = json;
	}

	public record CvVersion(UUID id, UUID offerId, int version, String status, UUID taskId, int profileVersion,
			JsonNode cv, JsonNode plan, String error, Instant createdAt) {
	}

	@Transactional
	public CvVersion generate(UUID offerId) {
		JobOffer offer = this.offers.get(offerId);
		if (offer.status() != JobOffer.Status.ANALYZED) {
			throw new CvException("L'offre n'est pas encore analysée.");
		}
		VersionedProfile profile = this.profiles.get();
		if (profile.version() == 0) {
			throw new CvException("Enregistre d'abord ton profil.");
		}
		Match match = this.matches.forOffer(offer).orElse(null);
		if (match == null || !"DONE".equals(match.status()) || match.stale()) {
			throw new CvException("La comparaison avec ton profil n'est pas terminée : réessaie dans un instant.");
		}
		int version = this.jdbc.sql("SELECT coalesce(max(version), 0) + 1 FROM cv_version WHERE offer_id = :offer")
			.param("offer", offerId)
			.query(Integer.class)
			.single();
		UUID id = UUID.randomUUID();
		Map<String, Object> payload = Map.of("offerId", offerId.toString(), "profile",
				this.json.convertValue(profile.data(), Map.class), "analysis",
				this.json.readValue(offer.analysisJson(), Map.class), "match",
				this.json.convertValue(match.result(), Map.class));
		AiTask task = this.tasks.enqueue(TASK_TYPE, payload, 6, "cv-" + id).task();
		this.jdbc.sql("""
				INSERT INTO cv_version (id, offer_id, version, status, task_id, profile_version)
				VALUES (:id, :offer, :version, 'GENERATING', :task, :profileVersion)""")
			.param("id", id)
			.param("offer", offerId)
			.param("version", version)
			.param("task", task.id())
			.param("profileVersion", profile.version())
			.update();
		return get(id);
	}

	/** Avant suppression d'une offre : annule les générations en cours et efface la copie du profil qu'elles portent. */
	public void scrubForOffer(UUID offerId) {
		this.jdbc.sql("SELECT task_id FROM cv_version WHERE offer_id = :offer AND task_id IS NOT NULL")
			.param("offer", offerId)
			.query(UUID.class)
			.list()
			.forEach(task -> this.tasks.cancelAndScrub(task, "Annulée : offre supprimée"));
	}

	public List<CvVersion> list(UUID offerId) {
		return this.jdbc.sql(SELECT + " WHERE offer_id = :offer ORDER BY version DESC")
			.param("offer", offerId)
			.query((rs, i) -> map(rs))
			.list()
			.stream()
			.map(this::sync)
			.toList();
	}

	public CvVersion get(UUID id) {
		return sync(find(id).orElseThrow(() -> new CvException("CV introuvable.")));
	}

	private Optional<CvVersion> find(UUID id) {
		return this.jdbc.sql(SELECT + " WHERE id = :id").param("id", id).query((rs, i) -> map(rs)).optional();
	}

	private CvVersion sync(CvVersion cv) {
		if (!"GENERATING".equals(cv.status()) || cv.taskId() == null) {
			return cv;
		}
		AiTask task = this.tasks.get(cv.taskId());
		if (task.status() == AiTaskStatus.DONE) {
			JsonNode result = this.json.readTree(task.resultJson());
			JsonNode content = result.path("cv");
			boolean blocked = false;
			for (JsonNode check : content.path("checks")) {
				blocked |= "BLOQUANT".equals(check.path("level").asString(""));
			}
			int updated = this.jdbc.sql("""
					UPDATE cv_version SET status = :status, cv = CAST(:cv AS jsonb), plan = CAST(:plan AS jsonb),
					    updated_at = now() WHERE id = :id AND status = 'GENERATING'""")
				.param("status", blocked ? "BLOCKED" : "READY")
				.param("cv", content.toString())
				.param("plan", result.path("plan").toString())
				.param("id", cv.id())
				.update();
			if (updated == 1) {
				// Le CV est recopié : la copie du profil portée par la tâche n'a plus de raison d'exister.
				this.tasks.cancelAndScrub(task.id(), null);
			}
		}
		else if (task.status() == AiTaskStatus.DEAD) {
			this.jdbc.sql("UPDATE cv_version SET status = 'FAILED', error = :error, updated_at = now() WHERE id = :id AND status = 'GENERATING'")
				.param("error", "La génération a échoué : " + task.lastError())
				.param("id", cv.id())
				.update();
		}
		else {
			return cv;
		}
		return find(cv.id()).orElseThrow();
	}

	private static final String SELECT = """
			SELECT id, offer_id, version, status, task_id, profile_version, cv::text AS cv, plan::text AS plan, error,
			       created_at FROM cv_version""";

	private CvVersion map(java.sql.ResultSet rs) throws java.sql.SQLException {
		String cv = rs.getString("cv");
		String plan = rs.getString("plan");
		return new CvVersion(rs.getObject("id", UUID.class), rs.getObject("offer_id", UUID.class), rs.getInt("version"),
				rs.getString("status"), rs.getObject("task_id", UUID.class), rs.getInt("profile_version"),
				cv == null ? null : this.json.readTree(cv), plan == null ? null : this.json.readTree(plan),
				rs.getString("error"), rs.getTimestamp("created_at").toInstant());
	}

	public static class CvException extends RuntimeException {

		public CvException(String message) {
			super(message);
		}
	}
}
