package dev.acip.discovery;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;

import dev.acip.notifications.NotificationService;
import dev.acip.offers.application.InvalidOfferException;
import dev.acip.offers.application.OfferService;
import dev.acip.offers.domain.JobOffer.Source;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

/**
 * Collecte des offres toutes les deux heures, que l'interface soit ouverte ou non (machine allumée et connectée).
 *
 * <p>Chaque source est une ligne de {@code discovery_source} : elle s'active, se désactive et se règle sans toucher
 * au code. Une offre déjà vue (même source, même identifiant externe) n'est pas réimportée ; une offre identique
 * venue d'une autre source est reconnue par son texte. Chaque passage est tracé dans {@code discovery_run}. Une
 * source sans clé d'API est marquée « non configurée » : rien n'est simulé.
 */
@Service
public class DiscoveryService {

	private static final Logger log = LoggerFactory.getLogger(DiscoveryService.class);

	public record SourceView(UUID id, String kind, String name, boolean enabled, JsonNode config, Instant lastRunAt,
			String lastStatus, String lastError, boolean configured) {
	}

	public record Run(UUID id, UUID sourceId, Instant startedAt, Instant finishedAt, String status, int found,
			int created, String message) {
	}

	private final JdbcClient jdbc;

	private final LbaClient lba;

	private final CareersClient careers;

	private final OfferService offers;

	private final NotificationService notifications;

	private final JsonMapper json;

	private final AtomicBoolean running = new AtomicBoolean();

	private final dev.acip.profile.application.ProfileService profiles;

	public DiscoveryService(JdbcClient jdbc, LbaClient lba, CareersClient careers, OfferService offers,
			NotificationService notifications, JsonMapper json, dev.acip.profile.application.ProfileService profiles) {
		this.profiles = profiles;
		this.jdbc = jdbc;
		this.lba = lba;
		this.careers = careers;
		this.offers = offers;
		this.notifications = notifications;
		this.json = json;
	}

	public List<SourceView> sources() {
		return this.jdbc.sql("SELECT id, kind, name, enabled, config::text AS config, last_run_at, last_status, last_error FROM discovery_source ORDER BY created_at")
			.query((rs, i) -> new SourceView(rs.getObject("id", UUID.class), rs.getString("kind"), rs.getString("name"),
					rs.getBoolean("enabled"), this.json.readTree(rs.getString("config")),
					rs.getTimestamp("last_run_at") == null ? null : rs.getTimestamp("last_run_at").toInstant(),
					rs.getString("last_status"), rs.getString("last_error"), configured(rs.getString("kind"))))
			.list();
	}

	public List<Run> runs() {
		return this.jdbc.sql("SELECT id, source_id, started_at, finished_at, status, found, created, message FROM discovery_run ORDER BY started_at DESC LIMIT 50")
			.query((rs, i) -> new Run(rs.getObject("id", UUID.class), rs.getObject("source_id", UUID.class),
					rs.getTimestamp("started_at").toInstant(),
					rs.getTimestamp("finished_at") == null ? null : rs.getTimestamp("finished_at").toInstant(),
					rs.getString("status"), rs.getInt("found"), rs.getInt("created"), rs.getString("message")))
			.list();
	}

	public void update(UUID id, Boolean enabled, JsonNode config) {
		if (enabled != null) {
			this.jdbc.sql("UPDATE discovery_source SET enabled = :e WHERE id = :id").param("e", enabled).param("id", id).update();
		}
		if (config != null && config.isObject()) {
			this.jdbc.sql("UPDATE discovery_source SET config = CAST(:c AS jsonb) WHERE id = :id")
				.param("c", config.toString())
				.param("id", id)
				.update();
		}
	}

	private boolean configured(String kind) {
		return switch (kind) {
			case "LBA" -> this.lba.configured();
			default -> true;
		};
	}

	/** Toutes les deux heures (réglable), et une première fois une minute après le démarrage. */
	@Scheduled(fixedDelayString = "${acip.discovery.interval:2h}", initialDelayString = "${acip.discovery.initial-delay:1m}")
	public void scheduled() {
		runAll();
	}

	/** Un seul passage à la fois : un déclenchement pendant un passage en cours est ignoré. */
	public List<Run> runAll() {
		if (!this.running.compareAndSet(false, true)) {
			return List.of();
		}
		try {
			List<Run> runs = new ArrayList<>();
			for (SourceView source : sources()) {
				if (source.enabled() && "LBA".equals(source.kind())) {
					runs.add(runLba(source));
				}
				if (source.enabled() && "CAREERS".equals(source.kind())) {
					runs.add(runCareers(source));
				}
			}
			return runs;
		}
		finally {
			this.running.set(false);
		}
	}

	Run runLba(SourceView source) {
		UUID runId = UUID.randomUUID();
		this.jdbc.sql("INSERT INTO discovery_run (id, source_id, status) VALUES (:id, :source, 'RUNNING')")
			.param("id", runId)
			.param("source", source.id())
			.update();
		if (!this.lba.configured()) {
			return finish(source, runId, "SKIPPED", 0, 0,
					"Clé d'API La bonne alternance absente : renseigne ACIP_LBA_TOKEN dans .env (compte gratuit sur api.apprentissage.beta.gouv.fr).");
		}
		try {
			JsonNode c = source.config();
			List<String> departements = new ArrayList<>();
			c.path("departements").forEach(d -> departements.add(d.asString("")));
			List<LbaClient.Job> jobs = this.lba.search(new LbaClient.Search(c.path("romes").asString(""), departements,
					c.path("targetDiplomaLevel").asString("")));
			int created = importJobs(source, jobs);
			if (created > 0) {
				this.notifications.notify("NEW_OFFERS", created + " nouvelle(s) offre(s) : " + source.name(),
						"Elles sont en cours d'analyse ; les plus pertinentes recevront un dossier automatiquement.",
						"/offres", "discovery-" + runId);
			}
			return finish(source, runId, "DONE", jobs.size(), created, null);
		}
		catch (RuntimeException ex) {
			log.warn("Collecte {} en échec : {}", source.name(), ex.getMessage());
			return finish(source, runId, "FAILED", 0, 0, ex.getMessage());
		}
	}

	/** Importe les offres jamais vues de cette source ; renvoie le nombre d'offres réellement nouvelles. */
	private int importJobs(SourceView source, List<LbaClient.Job> jobs) {
		int created = 0;
		for (LbaClient.Job job : jobs) {
			if (job.id() == null || job.title() == null) {
				continue;
			}
			boolean fresh = this.jdbc.sql("""
					INSERT INTO discovered_offer (source_id, external_id) VALUES (:source, :ext)
					ON CONFLICT (source_id, external_id) DO UPDATE SET last_seen = now()
					RETURNING (xmax = 0)""")
				.param("source", source.id())
				.param("ext", job.id())
				.query(Boolean.class)
				.single();
			if (!fresh) {
				continue;
			}
			try {
				OfferService.Imported imported = this.offers.fromDiscovery(Source.CONNECTOR, job.applyUrl(), LbaClient.asText(job));
				this.jdbc.sql("UPDATE discovered_offer SET offer_id = :offer WHERE source_id = :source AND external_id = :ext")
					.param("offer", imported.offer().id())
					.param("source", source.id())
					.param("ext", job.id())
					.update();
				if (imported.created()) {
					created++;
				}
			}
			catch (InvalidOfferException ex) {
				log.info("Offre {} ignorée : {}", job.id(), ex.getMessage());
			}
		}
		return created;
	}

	/** Lieux recherchés du profil (liste vide : aucun filtre de lieu). */
	private List<String> profileLocations() {
		try {
			var preferences = this.profiles.get().data().preferences();
			return preferences == null || preferences.locations() == null ? List.of() : preferences.locations().stream()
				.filter(l -> l != null && !l.isBlank())
				.map(String::strip)
				.toList();
		}
		catch (RuntimeException ex) {
			return List.of(); // pas encore de profil : pas de filtre de lieu
		}
	}

	/**
	 * Filtre de lieu : un lieu du profil (« Paris », « Lyon », « télétravail »…) suffit à retenir l'offre ; sans lieu
	 * dans le profil, le réglage de la source s'applique. Accents et majuscules sont ignorés.
	 */
	static java.util.regex.Pattern locationPattern(List<String> wanted, String fallbackRegex) {
		String regex = wanted.isEmpty() ? foldAccents(fallbackRegex)
				: wanted.stream().map(l -> java.util.regex.Pattern.quote(foldAccents(l))).collect(java.util.stream.Collectors.joining("|"));
		return java.util.regex.Pattern.compile(regex, java.util.regex.Pattern.CASE_INSENSITIVE);
	}

	static String foldAccents(String text) {
		return text == null ? "" : java.text.Normalizer.normalize(text, java.text.Normalizer.Form.NFD).replaceAll("\\p{M}+", "");
	}

	/** Sites carrières : entreprises suivies avec un ATS à API publique ; filtre contrat, domaine et lieux. */
	Run runCareers(SourceView source) {
		UUID runId = UUID.randomUUID();
		this.jdbc.sql("INSERT INTO discovery_run (id, source_id, status) VALUES (:id, :source, 'RUNNING')")
			.param("id", runId)
			.param("source", source.id())
			.update();
		java.util.regex.Pattern keywords = java.util.regex.Pattern.compile(source.config().path("keywords").asString("alternance"),
				java.util.regex.Pattern.CASE_INSENSITIVE | java.util.regex.Pattern.UNICODE_CASE);
		// Lieux : ceux du profil (« Lieux recherchés ») s'il y en a, sinon le réglage de la source ; vide = partout.
		java.util.regex.Pattern locations = locationPattern(profileLocations(), source.config().path("locations").asString(".*"));
		List<Map<String, Object>> companies = this.jdbc.sql(
				"SELECT id, name, ats_kind, ats_id FROM company WHERE enabled AND ats_kind IS NOT NULL ORDER BY name")
			.query()
			.listOfRows();
		if (companies.isEmpty()) {
			return finish(source, runId, "SKIPPED", 0, 0,
					"Aucune entreprise avec un ATS renseigné (Greenhouse, Lever ou SmartRecruiters) : complète la liste dans l'onglet Sources.");
		}
		int found = 0;
		int created = 0;
		List<String> errors = new ArrayList<>();
		for (Map<String, Object> c : companies) {
			String name = (String) c.get("name");
			try {
				List<LbaClient.Job> kept = new ArrayList<>();
				for (LbaClient.Job job : this.careers.fetch((String) c.get("ats_kind"), (String) c.get("ats_id"), name)) {
					String text = job.title() + " " + job.contractTypes() + " " + (job.description() == null ? "" : job.description());
					String where = job.address() == null || job.address().isBlank() ? text : job.address();
					if (keywords.matcher(text).find() && locations.matcher(foldAccents(where)).find()) {
						kept.add(this.careers.withDetails(job, (String) c.get("ats_id")));
					}
				}
				found += kept.size();
				created += importJobs(source, kept);
				companyStatus((UUID) c.get("id"), "DONE", null);
			}
			catch (RuntimeException ex) {
				errors.add(name + " : " + ex.getMessage());
				companyStatus((UUID) c.get("id"), "FAILED", ex.getMessage());
			}
		}
		if (created > 0) {
			this.notifications.notify("NEW_OFFERS", created + " nouvelle(s) offre(s) sur les sites carrières",
					"Elles sont en cours d'analyse.", "/offres", "discovery-" + runId);
		}
		return finish(source, runId, errors.isEmpty() ? "DONE" : "FAILED", found, created,
				errors.isEmpty() ? null : String.join(" ; ", errors));
	}

	private void companyStatus(UUID id, String status, String error) {
		this.jdbc.sql("UPDATE company SET last_run_at = now(), last_status = :s, last_error = :e WHERE id = :id")
			.param("s", status)
			.param("e", error)
			.param("id", id)
			.update();
	}

	private Run finish(SourceView source, UUID runId, String status, int found, int created, String message) {
		this.jdbc.sql("""
				UPDATE discovery_run SET status = :status, finished_at = now(), found = :found, created = :created,
				    message = :message WHERE id = :id""")
			.params(Map.of("status", status, "found", found, "created", created, "id", runId))
			.param("message", message)
			.update();
		this.jdbc.sql("UPDATE discovery_source SET last_run_at = now(), last_status = :status, last_error = :error WHERE id = :id")
			.param("status", status)
			.param("error", message)
			.param("id", source.id())
			.update();
		return runs().stream().filter(r -> r.id().equals(runId)).findFirst().orElseThrow();
	}
}
