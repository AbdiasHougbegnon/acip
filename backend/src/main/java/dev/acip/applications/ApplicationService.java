package dev.acip.applications;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import dev.acip.cv.application.CvService;
import dev.acip.cv.application.CvService.CvVersion;
import dev.acip.notifications.NotificationService;
import dev.acip.offers.application.OfferService;
import dev.acip.offers.domain.JobOffer;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Candidatures : du dossier prêt à l'envoi, en passant par l'approbation de l'utilisateur, jusqu'au suivi.
 *
 * <p>Un CV prêt (10 tests passés ou meilleur cycle retenu, aucun contrôle bloquant) ouvre une demande d'approbation
 * et attend l'utilisateur sans limite de temps. Un délai reste possible ({@code acip.approval.window} supérieur à 0) :
 * rappel avant l'échéance, puis expiration. Une absence de réponse ne vaut jamais autorisation. À l'approbation, le CV et la lettre sont figés : c'est cette
 * version, et elle seule, qui sera envoyée puis réutilisée pour l'entretien. Une offre n'est envoyée qu'une fois.
 */
@Service
public class ApplicationService {

	public enum Status {
		PENDING_APPROVAL, ON_HOLD, APPROVED, REJECTED, CORRECTION_REQUESTED, EXPIRED, SUBMITTED, REPLIED, INTERVIEW,
		CLOSED
	}

	public record Application(UUID id, UUID offerId, UUID cvVersionId, Status status, Instant approvalDeadline,
			Instant reminderSentAt, Instant decidedAt, String decisionNote, JsonNode sentDocuments, Instant submittedAt,
			String submissionChannel, String submissionProof, String outcome, Instant createdAt, Instant updatedAt,
			String offerTitle, String offerCompany, String offerUrl, String offerLocation, Integer cvVersion,
			Integer atsPassed, Integer atsApplicable, Integer fit, String priority, String submissionState,
			JsonNode submissionReport, dev.acip.offers.domain.ContractKind contract) {
	}

	public record Event(UUID id, String type, JsonNode data, Instant createdAt) {
	}

	public static class ApplicationException extends RuntimeException {

		public ApplicationException(String message) {
			super(message);
		}
	}

	private final JdbcClient jdbc;

	private final NotificationService notifications;

	private final CvService cvs;

	private final OfferService offers;

	private final JsonMapper json;

	private final Duration window;

	private final Duration reminder;

	private final dev.acip.aitasks.application.AiTaskService tasks;

	private final dev.acip.profile.application.ProfileService profiles;

	private final boolean autoSubmit;

	private final boolean clickSubmit;

	private final boolean acceptConsent;

	private final FrozenDocuments frozenDocuments;

	private final Delegation delegation;

	/**
	 * Mode délégation (§25), désactivé par défaut : l'utilisateur autorise à l'avance l'approbation des dossiers qui
	 * respectent des règles précises. Tout le reste attend sa décision ; le silence ne vaut jamais autorisation.
	 */
	public record Delegation(boolean enabled, int minFit, int minAtsPassed, List<String> priorities, List<String> companies,
			int maxPerDay) {

		boolean allows(Application app, long approvedToday) {
			if (!this.enabled || approvedToday >= this.maxPerDay) {
				return false;
			}
			boolean fit = app.fit() != null && app.fit() >= this.minFit;
			boolean ats = app.atsPassed() != null && app.atsApplicable() != null && app.atsPassed() >= this.minAtsPassed
					&& app.atsPassed() <= app.atsApplicable();
			boolean priority = this.priorities.isEmpty() || this.priorities.contains(app.priority());
			boolean company = this.companies.isEmpty() || (app.offerCompany() != null
					&& this.companies.stream().anyMatch(c -> app.offerCompany().equalsIgnoreCase(c.strip())));
			return fit && ats && priority && company;
		}
	}

	private final org.springframework.beans.factory.ObjectProvider<org.springframework.mail.javamail.JavaMailSender> mail;

	private final String smtpHost;

	private final String smtpFrom;

	public ApplicationService(JdbcClient jdbc, NotificationService notifications, CvService cvs, OfferService offers,
			JsonMapper json, @Value("${acip.approval.window:35m}") Duration window,
			@Value("${acip.approval.reminder-before:10m}") Duration reminder,
			dev.acip.aitasks.application.AiTaskService tasks, dev.acip.profile.application.ProfileService profiles,
			@Value("${acip.submission.auto:true}") boolean autoSubmit,
			@Value("${acip.submission.click-submit:true}") boolean clickSubmit,
			@Value("${acip.submission.accept-consent:false}") boolean acceptConsent, FrozenDocuments frozenDocuments,
			org.springframework.beans.factory.ObjectProvider<org.springframework.mail.javamail.JavaMailSender> mail,
			@Value("${spring.mail.host:}") String smtpHost, @Value("${acip.mail.from:}") String smtpFrom,
			@Value("${acip.delegation.enabled:false}") boolean delegationEnabled,
			@Value("${acip.delegation.min-fit:70}") int delegationMinFit,
			@Value("${acip.delegation.min-ats-passed:9}") int delegationMinAts,
			@Value("${acip.delegation.priorities:HAUTE}") List<String> delegationPriorities,
			@Value("${acip.delegation.companies:}") List<String> delegationCompanies,
			@Value("${acip.delegation.max-per-day:3}") int delegationMaxPerDay) {
		this.delegation = new Delegation(delegationEnabled, delegationMinFit, delegationMinAts,
				delegationPriorities.stream().filter(x -> !x.isBlank()).toList(),
				delegationCompanies.stream().filter(x -> !x.isBlank()).toList(), delegationMaxPerDay);
		this.frozenDocuments = frozenDocuments;
		this.mail = mail;
		this.smtpHost = smtpHost;
		this.smtpFrom = smtpFrom;
		this.tasks = tasks;
		this.profiles = profiles;
		this.autoSubmit = autoSubmit;
		this.clickSubmit = clickSubmit;
		this.acceptConsent = acceptConsent;
		this.jdbc = jdbc;
		this.notifications = notifications;
		this.cvs = cvs;
		this.offers = offers;
		this.json = json;
		this.window = window;
		this.reminder = reminder;
	}

	// --- Lecture ---

	public List<Application> list(Status status) {
		return this.jdbc.sql(SELECT + (status == null ? "" : " WHERE a.status = :status") + " ORDER BY a.created_at DESC")
			.params(status == null ? Map.<String, Object>of() : Map.<String, Object>of("status", status.name()))
			.query((rs, i) -> map(rs))
			.list();
	}

	public Application get(UUID id) {
		return this.jdbc.sql(SELECT + " WHERE a.id = :id")
			.param("id", id)
			.query((rs, i) -> map(rs))
			.optional()
			.orElseThrow(() -> new ApplicationException("Candidature introuvable."));
	}

	public List<Event> events(UUID id) {
		return this.jdbc.sql("SELECT id, type, data::text AS data, created_at FROM application_event WHERE application_id = :id ORDER BY created_at")
			.param("id", id)
			.query((rs, i) -> new Event(rs.getObject("id", UUID.class), rs.getString("type"),
					this.json.readTree(rs.getString("data")), rs.getTimestamp("created_at").toInstant()))
			.list();
	}

	// --- Ouverture, rappel, expiration : avancent seuls, que l'interface soit ouverte ou non ---

	@Scheduled(fixedDelayString = "${acip.approval.interval-ms:20000}")
	public void tick() {
		openForReadyCvs();
		remindAndExpire();
		followSubmissions();
	}

	/** Une demande d'approbation par CV prêt, pour la dernière version de chaque offre pas encore envoyée. */
	@Transactional
	public void openForReadyCvs() {
		List<Map<String, Object>> ready = this.jdbc.sql("""
				SELECT v.id, v.offer_id FROM cv_version v
				WHERE v.status = 'READY' AND NOT v.lab
				  AND v.version = (SELECT max(version) FROM cv_version w WHERE w.offer_id = v.offer_id AND NOT w.lab)
				  AND NOT EXISTS (SELECT 1 FROM application a WHERE a.cv_version_id = v.id)
				  AND NOT EXISTS (SELECT 1 FROM application a WHERE a.offer_id = v.offer_id
				                  AND a.status IN ('APPROVED', 'SUBMITTED', 'REPLIED', 'INTERVIEW', 'CLOSED',
				                                   'REJECTED'))""")
			.query()
			.listOfRows();
		for (Map<String, Object> row : ready) {
			UUID id = UUID.randomUUID();
			UUID offerId = (UUID) row.get("offer_id");
			Instant deadline = this.window.isPositive() ? Instant.now().plus(this.window) : null;
			replaceOlderRequests(offerId);
			int created = this.jdbc.sql("""
					INSERT INTO application (id, offer_id, cv_version_id, status, approval_deadline)
					VALUES (:id, :offer, :cv, 'PENDING_APPROVAL', :deadline) ON CONFLICT (cv_version_id) DO NOTHING""")
				.param("id", id)
				.param("offer", offerId)
				.param("cv", row.get("id"))
				.param("deadline", deadline == null ? null : java.sql.Timestamp.from(deadline), java.sql.Types.TIMESTAMP)
				.update();
			if (created == 1) {
				event(id, "APPROVAL_REQUESTED", deadline == null ? Map.of() : Map.of("deadline", deadline.toString()));
				Application app = get(id);
				long today = this.jdbc.sql("""
						SELECT count(*) FROM application_event WHERE type = 'DELEGATED_APPROVAL'
						AND created_at > date_trunc('day', now())""").query(Long.class).single();
				if (this.delegation.allows(app, today)) {
					event(id, "DELEGATED_APPROVAL", Map.of("minFit", this.delegation.minFit(), "minAtsPassed",
							this.delegation.minAtsPassed(), "priorities", this.delegation.priorities(), "maxPerDay",
							this.delegation.maxPerDay()));
					approve(id, "Approuvée par délégation (règles définies par l'utilisateur)");
					this.notifications.notify("DELEGATED_APPROVAL", "Approuvée par délégation : " + label(app),
							"Le dossier respectait tes règles de délégation ; l'envoi est lancé. Détail dans l'historique.",
							"/candidatures/" + id, "delegated-" + id);
					continue;
				}
				this.notifications.notify("APPROVAL_REQUESTED", "Candidature à approuver : " + label(app),
						"Dossier prêt : " + app.atsPassed() + "/" + app.atsApplicable() + " tests ATS réussis, adéquation "
								+ (app.fit() == null ? "?" : app.fit()) + ". " + (deadline == null
										? "Il t'attend, sans limite de temps ; sans ton accord, rien n'est envoyé."
										: "Tu as " + this.window.toMinutes()
												+ " minutes pour décider ; sans réponse, rien n'est envoyé."),
						"/candidatures/" + id, "approval-" + id);
			}
		}
	}

	/** Une nouvelle version remplace la demande encore ouverte de l'ancienne : un seul dossier à valider par offre. */
	private void replaceOlderRequests(UUID offerId) {
		for (UUID old : this.jdbc.sql("""
				SELECT id FROM application WHERE offer_id = :offer AND status IN ('PENDING_APPROVAL', 'ON_HOLD')""")
			.param("offer", offerId)
			.query(UUID.class)
			.list()) {
			if (move(old, List.of(Status.PENDING_APPROVAL, Status.ON_HOLD), Status.EXPIRED, null)) {
				event(old, "REPLACED_BY_NEW_VERSION", Map.of());
			}
		}
	}

	@Transactional
	public void remindAndExpire() {
		for (Application app : list(Status.PENDING_APPROVAL)) {
			Instant now = Instant.now();
			if (app.approvalDeadline() != null && now.isAfter(app.approvalDeadline())) {
				if (move(app.id(), List.of(Status.PENDING_APPROVAL), Status.EXPIRED, null)) {
					event(app.id(), "APPROVAL_EXPIRED", Map.of());
					this.notifications.notify("APPROVAL_EXPIRED", "Délai écoulé : " + label(app),
							"Aucune décision dans le délai : la candidature n'est pas envoyée. Tu peux encore l'approuver depuis l'appli.",
							"/candidatures/" + app.id(), "expired-" + app.id());
				}
			}
			else if (app.reminderSentAt() == null && app.approvalDeadline() != null
					&& now.isAfter(app.approvalDeadline().minus(this.reminder))) {
				this.jdbc.sql("UPDATE application SET reminder_sent_at = now() WHERE id = :id AND reminder_sent_at IS NULL")
					.param("id", app.id())
					.update();
				event(app.id(), "APPROVAL_REMINDER", Map.of());
				this.notifications.notify("APPROVAL_REMINDER", "Rappel : " + label(app) + " attend ta décision",
						"Il reste " + this.reminder.toMinutes() + " minutes avant l'expiration de la demande.",
						"/candidatures/" + app.id(), "reminder-" + app.id());
			}
		}
	}

	// --- Décisions de l'utilisateur ---

	@Transactional
	public Application approve(UUID id, String note) {
		Application app = get(id);
		CvVersion cv = this.cvs.get(app.cvVersionId());
		if (cv.lab()) {
			throw new ApplicationException("Une simulation (profil fictif) ne peut jamais être envoyée.");
		}
		if (!"READY".equals(cv.status())) {
			throw new ApplicationException("Ce dossier n'est pas prêt à l'envoi (statut " + cv.status() + ").");
		}
		boolean otherDossier = this.jdbc.sql("""
				SELECT EXISTS (SELECT 1 FROM application b JOIN cv_version w ON w.id = b.cv_version_id
				    WHERE b.offer_id = :offer AND b.id <> :id
				      AND (b.status IN ('APPROVED', 'SUBMITTED', 'REPLIED', 'INTERVIEW', 'CLOSED')
				           OR b.status IN ('PENDING_APPROVAL', 'ON_HOLD') AND w.version > :version))""")
			.param("offer", app.offerId())
			.param("id", id)
			.param("version", cv.version())
			.query(Boolean.class)
			.single();
		if (otherDossier) {
			throw new ApplicationException(
					"Un autre dossier existe pour cette offre, plus récent ou déjà validé : une offre n'est envoyée qu'une fois.");
		}
		JobOffer offer = this.offers.get(app.offerId());
		Map<String, Object> frozen = new java.util.LinkedHashMap<>();
		frozen.put("cvVersion", cv.version());
		frozen.put("cv", cv.cv());
		frozen.put("letter", cv.cv().path("letter"));
		frozen.put("report", cv.report());
		frozen.put("offerUrl", offer.url());
		frozen.put("offerText", offer.rawText());
		frozen.put("frozenAt", Instant.now().toString());
		int updated = this.jdbc.sql("""
				UPDATE application SET status = 'APPROVED', decided_at = now(), decision_note = :note,
				    sent_documents = CAST(:docs AS jsonb), updated_at = now()
				WHERE id = :id AND status IN ('PENDING_APPROVAL', 'ON_HOLD', 'EXPIRED')""")
			.param("note", note)
			.param("docs", this.json.writeValueAsString(frozen))
			.param("id", id)
			.update();
		if (updated != 1) {
			throw new ApplicationException("Cette candidature ne peut plus être approuvée (statut " + app.status() + ").");
		}
		event(id, "APPLICATION_APPROVED", note == null ? Map.of() : Map.of("note", note));
		if (this.autoSubmit && (offer.url() != null || FrozenDocuments.applyEmail(offer.rawText()).isPresent())) {
			startSubmission(id);
		}
		return get(id);
	}

	/**
	 * Lance la soumission dans Chrome (tâche application.submit du worker) : ouverture de l'offre, remplissage,
	 * envoi si rien ne bloque. Relançable tant que la candidature est approuvée et pas encore envoyée.
	 */
	@Transactional
	public Application startSubmission(UUID id) {
		Application app = get(id);
		if (app.status() != Status.APPROVED) {
			throw new ApplicationException("Seule une candidature approuvée et pas encore envoyée peut être soumise.");
		}
		java.util.Optional<String> email = FrozenDocuments.applyEmail(app.sentDocuments() == null ? null
				: app.sentDocuments().path("offerText").asString(null));
		if (app.offerUrl() == null || forbiddenSite(app.offerUrl()) && email.isPresent()) {
			if (email.isPresent()) {
				return sendByEmail(app, email.get());
			}
			throw new ApplicationException("Cette offre n'a ni adresse web ni adresse e-mail de candidature : envoi à faire à la main.");
		}
		var identity = this.json.valueToTree(this.profiles.get().data()).path("identity");
		Map<String, Object> values = new java.util.LinkedHashMap<>();
		for (String k : List.of("firstName", "lastName", "email", "phone", "address", "city", "postalCode", "linkedin",
				"github", "portfolio")) {
			if (identity.path(k).isString()) {
				values.put(k, identity.path(k).asString(""));
			}
		}
		JsonNode letter = app.sentDocuments() == null ? null : app.sentDocuments().path("letter");
		if (letter != null && letter.path("body").isString()) {
			values.put("letter", letter.path("body").asString(""));
		}
		Map<String, Object> files = new java.util.LinkedHashMap<>();
		files.put("cv", "/internal/applications/" + id + "/cv.pdf");
		if (letter != null && letter.isObject()) {
			files.put("letter", "/internal/applications/" + id + "/letter.pdf");
		}
		long attempt = this.jdbc.sql("SELECT count(*) FROM application_event WHERE application_id = :id AND type = 'SUBMISSION_STARTED'")
			.param("id", id)
			.query(Long.class)
			.single();
		var task = this.tasks.enqueue("application.submit", Map.of("applicationId", id.toString(), "url", app.offerUrl(),
				"values", values, "files", files, "clickSubmit", this.clickSubmit, "acceptConsent", this.acceptConsent,
				"allowRestricted", this.offers.allowsRestrictedSites()),
				9, "submit-" + id + "-" + attempt).task();
		this.jdbc.sql("""
				UPDATE application SET submission_task_id = :task, submission_state = 'QUEUED', submission_report = NULL,
				    updated_at = now() WHERE id = :id""")
			.param("task", task.id())
			.param("id", id)
			.update();
		event(id, "SUBMISSION_STARTED", Map.of("clickSubmit", this.clickSubmit));
		return get(id);
	}

	private boolean forbiddenSite(String url) {
		try {
			this.offers.checkUrl(url);
			return false;
		}
		catch (dev.acip.offers.application.InvalidOfferException ex) {
			return true;
		}
	}

	/**
	 * L'offre demande d'envoyer le dossier par e-mail : CV et lettre figés en pièces jointes, lettre dans le corps,
	 * depuis le serveur SMTP de l'utilisateur. « Envoyée » quand le serveur a accepté le message.
	 */
	private Application sendByEmail(Application app, String to) {
		var sender = this.mail.getIfAvailable();
		if (sender == null || this.smtpHost.isBlank() || this.smtpFrom.isBlank()) {
			report(app.id(), "NEEDS_USER", Map.of("status", "NEEDS_USER", "reason",
					"L'offre demande un envoi par e-mail à " + to + " : configure le SMTP dans .env, ou envoie le dossier toi-même."));
			return get(app.id());
		}
		try {
			var message = sender.createMimeMessage();
			var helper = new org.springframework.mail.javamail.MimeMessageHelper(message, true, "UTF-8");
			helper.setFrom(this.smtpFrom);
			helper.setTo(to);
			String title = app.offerTitle() == null ? "votre offre" : app.offerTitle();
			helper.setSubject("Candidature : " + title);
			JsonNode letter = app.sentDocuments().path("letter");
			StringBuilder body = new StringBuilder(letter.path("salutation").asString("Madame, Monsieur,")).append("\n\n");
			letter.path("paragraphs").forEach(p -> body.append(p.asString("")).append("\n\n"));
			body.append(letter.path("closing").asString("")).append("\n\n").append(letter.path("signature").asString(""));
			helper.setText(body.toString());
			helper.addAttachment("CV.pdf", new org.springframework.core.io.ByteArrayResource(this.frozenDocuments.cvPdf(app.sentDocuments())));
			if (letter.isObject()) {
				helper.addAttachment("Lettre_de_motivation.pdf",
						new org.springframework.core.io.ByteArrayResource(this.frozenDocuments.letterPdf(app.sentDocuments())));
			}
			sender.send(message);
		}
		catch (jakarta.mail.MessagingException | RuntimeException ex) {
			report(app.id(), "FAILED", Map.of("status", "FAILED", "reason", "E-mail non envoyé : " + ex.getMessage()));
			return get(app.id());
		}
		report(app.id(), "DONE", Map.of("status", "SUBMITTED", "channel", "EMAIL", "to", to));
		return submitted(app.id(), "EMAIL", "E-mail envoyé à " + to + " le " + Instant.now());
	}

	/** Suit les soumissions en cours : « envoyée » seulement si Chrome a vu une confirmation. */
	@Transactional
	public void followSubmissions() {
		List<Map<String, Object>> pending = this.jdbc.sql("""
				SELECT a.id, a.submission_task_id FROM application a
				WHERE a.submission_state = 'QUEUED' AND a.submission_task_id IS NOT NULL""")
			.query()
			.listOfRows();
		for (Map<String, Object> row : pending) {
			UUID id = (UUID) row.get("id");
			var task = this.tasks.get((UUID) row.get("submission_task_id"));
			if (task.status() == dev.acip.aitasks.domain.AiTaskStatus.DEAD) {
				report(id, "FAILED", Map.of("reason", String.valueOf(task.lastError())));
				Application app = get(id);
				this.notifications.notify("SUBMISSION_FAILED", "Envoi automatique impossible : " + label(app),
						"Termine la candidature à la main (documents figés dans la fiche). " + task.lastError(),
						"/candidatures/" + id, "submit-failed-" + task.id());
				this.tasks.cancelAndScrub(task.id(), null);
				continue;
			}
			if (task.status() != dev.acip.aitasks.domain.AiTaskStatus.DONE) {
				continue;
			}
			JsonNode result = this.json.readTree(task.resultJson());
			// Le résultat est toujours enregistré et signalé, même si l'utilisateur a changé le statut entre-temps
			// (par exemple en cliquant « J'ai envoyé » pendant que Chrome travaillait).
			if (get(id).status() != Status.APPROVED) {
				boolean sent = "SUBMITTED".equals(result.path("status").asString(""));
				report(id, sent ? "DONE" : "NEEDS_USER", this.json.convertValue(result, Map.class));
				Application app = get(id);
				this.notifications.notify("SUBMISSION_NEEDS_USER",
						(sent ? "Chrome a aussi envoyé : " : "L'envoi automatique n'a pas abouti : ") + label(app),
						(sent ? "Vérifie que l'offre ne reçoit pas deux candidatures. "
								: result.path("reason").asString("Action requise.")
										+ " Tu avais déjà marqué cette candidature comme envoyée : vérifie que c'est vrai. ")
								+ "Détail dans la fiche.",
						"/candidatures/" + id, "submit-late-" + task.id());
				this.tasks.cancelAndScrub(task.id(), null);
				continue;
			}
			if ("SUBMITTED".equals(result.path("status").asString(""))) {
				report(id, "DONE", this.json.convertValue(result, Map.class));
				String proof ="Chrome : " + result.path("confirmation").asString("confirmation reçue")
						+ (result.path("screenshot").isString() ? " (capture : " + result.path("screenshot").asString("") + ")" : "");
				submitted(id, "CHROME", proof);
			}
			else {
				report(id, "NEEDS_USER", this.json.convertValue(result, Map.class));
				Application app = get(id);
				this.notifications.notify("SUBMISSION_NEEDS_USER", "À finir dans Chrome : " + label(app),
						result.path("reason").asString("Action requise.") + " Ouvre l'offre, termine l'envoi, puis clique « J'ai envoyé ».",
						"/candidatures/" + id, "submit-user-" + task.id());
			}
			this.tasks.cancelAndScrub(task.id(), null);
		}
	}

	private void report(UUID id, String state, Map<?, ?> report) {
		this.jdbc.sql("""
				UPDATE application SET submission_state = :state, submission_report = CAST(:report AS jsonb), updated_at = now()
				WHERE id = :id""")
			.param("state", state)
			.param("report", this.json.writeValueAsString(report))
			.param("id", id)
			.update();
		event(id, "SUBMISSION_" + state, Map.of());
	}

	@Transactional
	public Application reject(UUID id, String note) {
		return decide(id, List.of(Status.PENDING_APPROVAL, Status.ON_HOLD, Status.EXPIRED, Status.APPROVED),
				Status.REJECTED, "APPLICATION_REJECTED", note);
	}

	@Transactional
	public Application hold(UUID id, String note) {
		return decide(id, List.of(Status.PENDING_APPROVAL), Status.ON_HOLD, "APPLICATION_ON_HOLD", note);
	}

	/** Demande de correction : la candidature est close et une nouvelle version du dossier est générée. */
	@Transactional
	public Application requestCorrection(UUID id, String note) {
		Application app = decide(id, List.of(Status.PENDING_APPROVAL, Status.ON_HOLD, Status.EXPIRED, Status.APPROVED),
				Status.CORRECTION_REQUESTED, "CORRECTION_REQUESTED", note);
		CvVersion next = this.cvs.generate(app.offerId());
		event(id, "REGENERATION_STARTED", Map.of("cvVersion", next.version()));
		return get(id);
	}

	/** Envoi déclaré (manuel, ou confirmé après la soumission dans Chrome) : une seule fois par offre. */
	@Transactional
	public Application submitted(UUID id, String channel, String proof) {
		Application app = get(id);
		if (app.status() != Status.APPROVED) {
			throw new ApplicationException("Seule une candidature approuvée peut être envoyée.");
		}
		try {
			int updated = this.jdbc.sql("""
					UPDATE application SET status = 'SUBMITTED', submitted_at = now(), submission_channel = :channel,
					    submission_proof = :proof, updated_at = now()
					WHERE id = :id AND status = 'APPROVED'""")
				.param("channel", channel == null || channel.isBlank() ? "MANUEL" : channel)
				.param("proof", proof)
				.param("id", id)
				.update();
			if (updated != 1) {
				throw new ApplicationException("Cette candidature a changé entre-temps.");
			}
		}
		catch (DuplicateKeyException ex) {
			throw new ApplicationException("Une candidature a déjà été envoyée pour cette offre : aucun second envoi.");
		}
		event(id, "APPLICATION_SUBMITTED", Map.of("channel", channel == null ? "MANUEL" : channel));
		this.notifications.notify("APPLICATION_SUBMITTED", "Candidature envoyée : " + label(app),
				"Envoi enregistré" + (proof == null || proof.isBlank() ? "." : " : " + proof), "/candidatures/" + id,
				"submitted-" + id);
		return get(id);
	}

	/** Réponse du recruteur : réponse simple, entretien, ou dossier clos. */
	@Transactional
	public Application response(UUID id, Status kind, String note) {
		if (kind != Status.REPLIED && kind != Status.INTERVIEW && kind != Status.CLOSED) {
			throw new ApplicationException("Réponse inconnue.");
		}
		Application app = decide(id, List.of(Status.SUBMITTED, Status.REPLIED, Status.INTERVIEW), kind,
				kind == Status.INTERVIEW ? "INTERVIEW_DETECTED" : "RECRUITER_RESPONSE_RECEIVED", note);
		this.jdbc.sql("UPDATE application SET outcome = :note WHERE id = :id").param("note", note).param("id", id).update();
		if (kind == Status.INTERVIEW) {
			this.notifications.notify("INTERVIEW", "Entretien : " + label(app),
					"Prépare-toi avec la liste des prérequis de l'offre et les documents envoyés.",
					"/offres?offre=" + app.offerId(), "interview-" + id + "-" + Instant.now().getEpochSecond() / 3600);
		}
		return get(id);
	}

	private Application decide(UUID id, List<Status> from, Status to, String eventType, String note) {
		Application app = get(id);
		if (!move(id, from, to, note)) {
			throw new ApplicationException("Action impossible depuis le statut " + app.status() + ".");
		}
		event(id, eventType, note == null ? Map.of() : Map.of("note", note));
		return get(id);
	}

	private boolean move(UUID id, List<Status> from, Status to, String note) {
		return this.jdbc.sql("""
				UPDATE application SET status = :to, decided_at = coalesce(decided_at, now()),
				    decision_note = coalesce(:note, decision_note), updated_at = now()
				WHERE id = :id AND status IN (:from)""")
			.param("to", to.name())
			.param("note", note)
			.param("id", id)
			.param("from", from.stream().map(Enum::name).toList())
			.update() == 1;
	}

	private void event(UUID applicationId, String type, Map<String, ?> data) {
		this.jdbc.sql("INSERT INTO application_event (id, application_id, type, data) VALUES (:id, :app, :type, CAST(:data AS jsonb))")
			.param("id", UUID.randomUUID())
			.param("app", applicationId)
			.param("type", type)
			.param("data", this.json.writeValueAsString(data))
			.update();
	}

	private static String label(Application app) {
		return String.join(" | ", java.util.stream.Stream.of(app.offerTitle(), app.offerCompany())
			.filter(x -> x != null && !x.isBlank())
			.toList());
	}

	private static final String SELECT = """
			SELECT a.id, a.offer_id, a.cv_version_id, a.status, a.approval_deadline, a.reminder_sent_at, a.decided_at,
			       a.decision_note, a.sent_documents::text AS sent_documents, a.submitted_at, a.submission_channel,
			       a.submission_proof, a.outcome, a.created_at, a.updated_at,
			       o.title, o.company, o.url, o.location, v.version, v.ats_passed, v.ats_applicable, m.fit, m.priority,
			       a.submission_state, a.submission_report::text AS submission_report,
			       o.analysis->>'contractType' AS contract_type, o.raw_text
			FROM application a
			JOIN job_offer o ON o.id = a.offer_id
			JOIN cv_version v ON v.id = a.cv_version_id
			LEFT JOIN offer_match m ON m.offer_id = a.offer_id""";

	private Application map(ResultSet rs) throws SQLException {
		return new Application(rs.getObject("id", UUID.class), rs.getObject("offer_id", UUID.class),
				rs.getObject("cv_version_id", UUID.class), Status.valueOf(rs.getString("status")),
				instant(rs, "approval_deadline"), instant(rs, "reminder_sent_at"), instant(rs, "decided_at"),
				rs.getString("decision_note"),
				rs.getString("sent_documents") == null ? null : this.json.readTree(rs.getString("sent_documents")),
				instant(rs, "submitted_at"), rs.getString("submission_channel"), rs.getString("submission_proof"),
				rs.getString("outcome"), instant(rs, "created_at"), instant(rs, "updated_at"), rs.getString("title"),
				rs.getString("company"), rs.getString("url"), rs.getString("location"), (Integer) rs.getObject("version"),
				(Integer) rs.getObject("ats_passed"), (Integer) rs.getObject("ats_applicable"),
				(Integer) rs.getObject("fit"), rs.getString("priority"), rs.getString("submission_state"),
				rs.getString("submission_report") == null ? null : this.json.readTree(rs.getString("submission_report")),
				dev.acip.offers.domain.ContractKind.of(rs.getString("contract_type"), rs.getString("title"),
						rs.getString("raw_text")));
	}

	private static Instant instant(ResultSet rs, String column) throws SQLException {
		var t = rs.getTimestamp(column);
		return t == null ? null : t.toInstant();
	}
}
