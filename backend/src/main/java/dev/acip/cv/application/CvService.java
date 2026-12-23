package dev.acip.cv.application;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.regex.Pattern;

import dev.acip.aitasks.application.AiTaskService;
import dev.acip.aitasks.domain.AiTask;
import dev.acip.aitasks.domain.AiTaskStatus;
import dev.acip.cv.render.CvRenderFacts;
import dev.acip.offers.application.OfferMatchService;
import dev.acip.offers.application.OfferMatchService.Match;
import dev.acip.offers.application.OfferService;
import dev.acip.offers.domain.JobOffer;
import dev.acip.profile.application.ProfileService;
import dev.acip.profile.application.ProfileService.VersionedProfile;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Versions du CV d'une offre et boucle « générer → rendre → évaluer → optimiser ».
 *
 * <p>Cycle 0 : génération (tâche {@code cv.generate}, Crews 2 et 3). Chaque cycle est rendu en PDF et DOCX, puis
 * soumis aux 10 tests ATS ({@code ats.evaluate}). S'il reste des échecs corrigeables, l'optimiseur
 * ({@code cv.optimize}, Crew 6) réécrit les parties visées et un nouveau cycle commence. La boucle s'arrête à
 * 10/10, sans échec corrigeable, sans progrès, ou après {@value #MAX_OPTIMIZATIONS} optimisation ; la version retient
 * le meilleur cycle. Rien ne bloque un CV : le worker retire les phrases fausses et les signale.
 *
 * <p>La boucle avance d'elle-même (tâche planifiée), que l'interface soit ouverte ou non.
 */
@Service
public class CvService {

	public static final String TASK_TYPE = "cv.generate";

	public static final String EVALUATE_TASK_TYPE = "ats.evaluate";

	public static final String OPTIMIZE_TASK_TYPE = "cv.optimize";

	/** Une seule : sur les dossiers réels, la première apporte presque tout le gain, les suivantes l'annulent souvent. */
	static final int MAX_OPTIMIZATIONS = 1;

	private static final Logger log = LoggerFactory.getLogger(CvService.class);

	private final JdbcClient jdbc;

	private final AiTaskService tasks;

	private final OfferService offers;

	private final OfferMatchService matches;

	private final ProfileService profiles;

	private final CvRenderFacts renderFacts;

	private final JsonMapper json;

	public CvService(JdbcClient jdbc, AiTaskService tasks, OfferService offers, OfferMatchService matches,
			ProfileService profiles, CvRenderFacts renderFacts, JsonMapper json) {
		this.jdbc = jdbc;
		this.tasks = tasks;
		this.offers = offers;
		this.matches = matches;
		this.profiles = profiles;
		this.renderFacts = renderFacts;
		this.json = json;
	}

	public record CvVersion(UUID id, UUID offerId, int version, String status, UUID taskId, int profileVersion,
			int cycle, Integer bestCycle, JsonNode cv, JsonNode plan, JsonNode report, Integer atsPassed,
			Integer atsApplicable, Integer atsScore, String error, Instant createdAt, boolean lab) {
	}

	public record Cycle(int cycle, JsonNode report, Instant createdAt) {
	}

	@Transactional
	public CvVersion generate(UUID offerId) {
		return generate(offerId, false);
	}

	/**
	 * Nouvelle version du dossier. En mode laboratoire, le profil réel n'est pas transmis : le worker construit un
	 * profil fictif idéal pour l'offre ; la version est marquée et ne sera jamais proposée à l'envoi.
	 */
	@Transactional
	public CvVersion generate(UUID offerId, boolean lab) {
		JobOffer offer = this.offers.get(offerId);
		if (offer.status() != JobOffer.Status.ANALYZED) {
			throw new CvException("L'offre n'est pas encore analysée.");
		}
		VersionedProfile profile = this.profiles.get();
		if (!lab && profile.version() == 0) {
			throw new CvException("Enregistre d'abord ton profil.");
		}
		// La comparaison aide la rédaction sans la conditionner : absente ou périmée, le CV est écrit quand même.
		Match match = lab ? null : this.matches.forOffer(offer).orElse(null);
		int version = this.jdbc.sql("SELECT coalesce(max(version), 0) + 1 FROM cv_version WHERE offer_id = :offer")
			.param("offer", offerId)
			.query(Integer.class)
			.single();
		UUID id = UUID.randomUUID();
		Map<String, Object> payload = lab
				? Map.of("offerId", offerId.toString(), "lab", true, "analysis",
						this.json.readValue(offer.analysisJson(), Map.class), "match", Map.of())
				: Map.of("offerId", offerId.toString(), "profile", this.json.convertValue(profile.data(), Map.class),
						"analysis", this.json.readValue(offer.analysisJson(), Map.class), "match",
						match == null || match.result() == null ? Map.of()
								: this.json.convertValue(match.result(), Map.class));
		AiTask task = this.tasks.enqueue(TASK_TYPE, payload, 6, "cv-" + id).task();
		this.jdbc.sql("""
				INSERT INTO cv_version (id, offer_id, version, status, task_id, profile_version, lab)
				VALUES (:id, :offer, :version, 'GENERATING', :task, :profileVersion, :lab)""")
			.param("lab", lab)
			.param("id", id)
			.param("offer", offerId)
			.param("version", version)
			.param("task", task.id())
			.param("profileVersion", profile.version())
			.update();
		return get(id);
	}

	/** Avant suppression d'une offre : annule les tâches en cours et efface la copie du profil qu'elles portent. */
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
			.map(this::advance)
			.toList();
	}

	public CvVersion get(UUID id) {
		return advance(find(id).orElseThrow(() -> new CvException("CV introuvable.")));
	}

	public List<Cycle> cycles(UUID id) {
		return this.jdbc.sql("SELECT cycle, report::text AS report, created_at FROM cv_cycle WHERE cv_version_id = :id ORDER BY cycle")
			.param("id", id)
			.query((rs, i) -> new Cycle(rs.getInt("cycle"), readTree(rs.getString("report")),
					rs.getTimestamp("created_at").toInstant()))
			.list();
	}

	/** Fait avancer toutes les versions en cours, même sans personne devant l'écran. */
	@Scheduled(fixedDelayString = "${acip.cv.advance-interval-ms:10000}")
	public void advanceAll() {
		List<UUID> running = this.jdbc
			.sql("SELECT id FROM cv_version WHERE status IN ('GENERATING', 'EVALUATING', 'OPTIMIZING')")
			.query(UUID.class)
			.list();
		for (UUID id : running) {
			try {
				find(id).ifPresent(this::advance);
			}
			catch (RuntimeException ex) {
				log.warn("Version de CV {} : étape impossible pour l'instant ({})", id, ex.getMessage());
			}
		}
	}

	// --- Machine à états ---

	private CvVersion advance(CvVersion cv) {
		if (cv.taskId() == null || !List.of("GENERATING", "EVALUATING", "OPTIMIZING").contains(cv.status())) {
			return cv;
		}
		AiTask task = this.tasks.get(cv.taskId());
		if (task.status() == AiTaskStatus.DEAD) {
			failed(cv, task);
		}
		else if (task.status() == AiTaskStatus.DONE) {
			JsonNode result = readTree(task.resultJson());
			switch (cv.status()) {
				case "GENERATING" -> generated(cv, task, result);
				case "OPTIMIZING" -> optimized(cv, task, result);
				default -> evaluated(cv, task, result);
			}
		}
		else {
			return cv;
		}
		return find(cv.id()).orElseThrow();
	}

	private void generated(CvVersion cv, AiTask task, JsonNode result) {
		this.jdbc.sql("""
				UPDATE cv_version SET plan = CAST(:plan AS jsonb), synthetic_profile = CAST(:synthetic AS jsonb)
				WHERE id = :id""")
			.param("plan", result.path("plan").toString())
			.param("synthetic", result.path("syntheticProfile").isObject() ? result.path("syntheticProfile").toString() : null)
			.param("id", cv.id())
			.update();
		startCycle(cv, task, 0, result.path("cv"));
	}

	private void optimized(CvVersion cv, AiTask task, JsonNode result) {
		startCycle(cv, task, cv.cycle() + 1, result.path("cv"));
	}

	/** Enregistre le contenu du cycle, le rend en PDF et DOCX, et lance les 10 tests ATS sur ces fichiers. */
	private void startCycle(CvVersion cv, AiTask finished, int cycle, JsonNode generated) {
		JsonNode content = this.renderFacts.fitted(generated); // une page, retraits notés dans « fitted »
		this.jdbc.sql("""
				INSERT INTO cv_cycle (cv_version_id, cycle, cv) VALUES (:id, :cycle, CAST(:cv AS jsonb))
				ON CONFLICT (cv_version_id, cycle) DO NOTHING""")
			.param("id", cv.id())
			.param("cycle", cycle)
			.param("cv", content.toString())
			.update();
		JobOffer offer = this.offers.get(cv.offerId());
		Match match = this.matches.forOffer(offer).orElse(null);
		Map<String, Object> payload = Map.of("cv", this.json.convertValue(content, Map.class), "analysis",
				this.json.readValue(offer.analysisJson(), Map.class), "match",
				match == null || match.result() == null ? Map.of() : this.json.convertValue(match.result(), Map.class),
				"rendered", this.renderFacts.of(content));
		AiTask evaluation = this.tasks.enqueue(EVALUATE_TASK_TYPE, payload, 7, "cv-eval-" + cv.id() + "-" + cycle).task();
		if (transition(cv, finished.id(), "EVALUATING", evaluation.id(), cycle, content)) {
			this.tasks.cancelAndScrub(finished.id(), null);
		}
	}

	private void evaluated(CvVersion cv, AiTask task, JsonNode result) {
		JsonNode report = result.path("report");
		this.jdbc.sql("UPDATE cv_cycle SET report = CAST(:report AS jsonb) WHERE cv_version_id = :id AND cycle = :cycle")
			.param("report", report.toString())
			.param("id", cv.id())
			.param("cycle", cv.cycle())
			.update();
		if (shouldStop(cv, report)) {
			finish(cv, task.id());
			return;
		}
		JsonNode profileData = cv.lab() ? syntheticProfile(cv.id()) : this.json.valueToTree(this.profiles.get().data());
		JobOffer offer = this.offers.get(cv.offerId());
		JsonNode content = cycleContent(cv.id(), cv.cycle());
		Map<String, Object> payload = Map.of("profile", this.json.convertValue(profileData, Map.class), "analysis",
				this.json.readValue(offer.analysisJson(), Map.class), "cv", this.json.convertValue(content, Map.class),
				"report", this.json.convertValue(report, Map.class), "plan",
				cv.plan() == null ? Map.of() : this.json.convertValue(cv.plan(), Map.class));
		AiTask optimize = this.tasks.enqueue(OPTIMIZE_TASK_TYPE, payload, 6, "cv-opt-" + cv.id() + "-" + (cv.cycle() + 1))
			.task();
		if (transition(cv, task.id(), "OPTIMIZING", optimize.id(), cv.cycle(), null)) {
			this.tasks.cancelAndScrub(task.id(), null);
		}
	}

	/** Arrêt : 10/10 (sur les tests applicables), plus rien de corrigeable, plus de progrès, ou trop de cycles. */
	private boolean shouldStop(CvVersion cv, JsonNode report) {
		int passed = report.path("passed").asInt();
		int applicable = report.path("applicable").asInt();
		if (passed >= applicable || report.path("correctable").isEmpty() || cv.cycle() >= MAX_OPTIMIZATIONS) {
			return true;
		}
		if (cv.cycle() > 0) {
			JsonNode previous = cycles(cv.id()).stream()
				.filter(c -> c.cycle() == cv.cycle() - 1)
				.map(Cycle::report)
				.findFirst()
				.orElse(null);
			if (previous != null) {
				boolean morePassed = passed > previous.path("passed").asInt();
				boolean betterScore = report.path("score").asInt() >= previous.path("score").asInt() + 2;
				return !morePassed && !betterScore; // stagnation
			}
		}
		return false;
	}

	/** Retient le meilleur cycle : d'abord sans faute connue, puis le plus de tests réussis, puis le score moyen. */
	private void finish(CvVersion cv, UUID lastTask) {
		String hiring = this.offers.get(cv.offerId()).company();
		Optional<Cycle> best = cycles(cv.id()).stream()
			.filter(c -> c.report() != null)
			.max(Comparator.<Cycle>comparingInt(c -> faulty(cycleContent(cv.id(), c.cycle()), hiring) ? 0 : 1)
				.thenComparingInt(c -> c.report().path("passed").asInt())
				.thenComparingInt(c -> c.report().path("score").asInt()));
		if (best.isEmpty()) {
			this.jdbc.sql("UPDATE cv_version SET status = 'FAILED', error = :error, updated_at = now() WHERE id = :id")
				.param("error", "Aucun cycle évalué.")
				.param("id", cv.id())
				.update();
			return;
		}
		JsonNode content = cycleContent(cv.id(), best.get().cycle());
		JsonNode report = best.get().report();
		int updated = this.jdbc.sql("""
				UPDATE cv_version SET status = 'READY', cv = CAST(:cv AS jsonb), report = CAST(:report AS jsonb),
				    best_cycle = :best, ats_passed = :passed, ats_applicable = :applicable, ats_score = :score,
				    updated_at = now()
				WHERE id = :id AND status IN ('EVALUATING', 'OPTIMIZING', 'GENERATING')""")
			.param("cv", content.toString())
			.param("report", report.toString())
			.param("best", best.get().cycle())
			.param("passed", report.path("passed").asInt())
			.param("applicable", report.path("applicable").asInt())
			.param("score", report.path("score").isNumber() ? report.path("score").asInt() : null)
			.param("id", cv.id())
			.update();
		if (updated == 1 && lastTask != null) {
			this.tasks.cancelAndScrub(lastTask, null);
		}
	}

	/** Une faute qui départage deux cycles sans jamais bloquer : entreprise qui recrute citée dans une expérience passée. */
	static boolean faulty(JsonNode cv, String hiringCompany) {
		if (hiringCompany == null || hiringCompany.isBlank()) {
			return false;
		}
		String name = hiringCompany.strip();
		for (JsonNode experience : cv.path("experiences")) {
			if (name.equalsIgnoreCase(experience.path("company").asString("").strip())) {
				return false; // le candidat y a vraiment travaillé
			}
		}
		Pattern cited = Pattern.compile("(?<![\\p{L}\\p{N}])" + Pattern.quote(name) + "(?![\\p{L}\\p{N}])",
				Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);
		for (JsonNode experience : cv.path("experiences")) {
			StringBuilder text = new StringBuilder(experience.path("title").asString(""));
			experience.path("bullets").forEach(bullet -> text.append('\n').append(bullet.asString("")));
			if (cited.matcher(text).find()) {
				return true;
			}
		}
		return false;
	}

	private void failed(CvVersion cv, AiTask task) {
		boolean evaluated = cycles(cv.id()).stream().anyMatch(c -> c.report() != null);
		if (evaluated) {
			finish(cv, task.id()); // une optimisation échouée ne perd pas les cycles déjà évalués
			return;
		}
		this.jdbc.sql("UPDATE cv_version SET status = 'FAILED', error = :error, updated_at = now() WHERE id = :id AND task_id = :task")
			.param("error", "Échec : " + task.lastError())
			.param("id", cv.id())
			.param("task", task.id())
			.update();
	}

	/** Passage d'état protégé : seul l'appel qui voit encore l'ancienne tâche fait avancer la version. */
	private boolean transition(CvVersion cv, UUID fromTask, String status, UUID toTask, int cycle, JsonNode content) {
		return this.jdbc.sql("""
				UPDATE cv_version SET status = :status, task_id = :to, cycle = :cycle,
				    cv = coalesce(CAST(:cv AS jsonb), cv), updated_at = now()
				WHERE id = :id AND task_id = :from""")
			.param("status", status)
			.param("to", toTask)
			.param("cycle", cycle)
			.param("cv", content == null ? null : content.toString())
			.param("id", cv.id())
			.param("from", fromTask)
			.update() == 1;
	}

	private JsonNode syntheticProfile(UUID id) {
		return readTree(this.jdbc.sql("SELECT synthetic_profile::text FROM cv_version WHERE id = :id")
			.param("id", id)
			.query(String.class)
			.single());
	}

	private JsonNode cycleContent(UUID id, int cycle) {
		return readTree(this.jdbc.sql("SELECT cv::text FROM cv_cycle WHERE cv_version_id = :id AND cycle = :cycle")
			.param("id", id)
			.param("cycle", cycle)
			.query(String.class)
			.single());
	}

	private Optional<CvVersion> find(UUID id) {
		return this.jdbc.sql(SELECT + " WHERE id = :id").param("id", id).query((rs, i) -> map(rs)).optional();
	}

	private static final String SELECT = """
			SELECT id, offer_id, version, status, task_id, profile_version, cycle, best_cycle, cv::text AS cv,
			       plan::text AS plan, report::text AS report, ats_passed, ats_applicable, ats_score, error, created_at, lab
			FROM cv_version""";

	private CvVersion map(ResultSet rs) throws SQLException {
		return new CvVersion(rs.getObject("id", UUID.class), rs.getObject("offer_id", UUID.class), rs.getInt("version"),
				rs.getString("status"), rs.getObject("task_id", UUID.class), rs.getInt("profile_version"),
				rs.getInt("cycle"), (Integer) rs.getObject("best_cycle"), readTree(rs.getString("cv")),
				readTree(rs.getString("plan")), readTree(rs.getString("report")), (Integer) rs.getObject("ats_passed"),
				(Integer) rs.getObject("ats_applicable"), (Integer) rs.getObject("ats_score"), rs.getString("error"),
				rs.getTimestamp("created_at").toInstant(), rs.getBoolean("lab"));
	}

	private JsonNode readTree(String value) {
		return value == null ? null : this.json.readTree(value);
	}

	public static class CvException extends RuntimeException {

		public CvException(String message) {
			super(message);
		}
	}
}
