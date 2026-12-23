package dev.acip.offers.application;

import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.nio.charset.StandardCharsets;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import dev.acip.aitasks.application.AiTaskService;
import dev.acip.aitasks.domain.AiTask;
import dev.acip.aitasks.domain.AiTaskStatus;
import dev.acip.offers.domain.JobOffer;
import dev.acip.offers.domain.JobOffer.Source;
import dev.acip.offers.domain.JobOffer.Status;
import dev.acip.offers.domain.OfferAnalysis;
import dev.acip.offers.infrastructure.JdbcOfferStore;
import dev.acip.profile.application.UploadReader;
import jakarta.validation.ConstraintViolation;
import jakarta.validation.Validator;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Import des offres (texte collé, fichier, page web) et leur analyse par la Crew « Job Intelligence » du worker
 * (tâche {@code offer.analyze}). Une même offre importée deux fois n'est enregistrée qu'une fois.
 */
@Service
public class OfferService {

	public static final String ANALYZE_TASK_TYPE = "offer.analyze";

	static final int MAX_TEXT_CHARS = 40_000;

	private final JdbcOfferStore store;

	private final OfferFetcher fetcher;

	private final UploadReader reader;

	private final AiTaskService tasks;

	private final JsonMapper json;

	private final Validator validator;

	private final TransactionTemplate transaction;

	public OfferService(JdbcOfferStore store, OfferFetcher fetcher, UploadReader reader, AiTaskService tasks,
			JsonMapper json, Validator validator, TransactionTemplate transaction) {
		this.transaction = transaction;
		this.store = store;
		this.fetcher = fetcher;
		this.reader = reader;
		this.tasks = tasks;
		this.json = json;
		this.validator = validator;
	}

	public record Imported(JobOffer offer, boolean created) {
	}

	public Imported fromText(String text) {
		return save(Source.TEXT, null, null, text);
	}

	public Imported fromUrl(String url) {
		return fromUrl(url, true);
	}

	/**
	 * Importe une offre par son adresse. Pour LinkedIn, Indeed et Glassdoor (si l'utilisateur les a autorisés), la page
	 * est lue par le Chrome d'ACIP avec ses connexions ({@code allowBrowser}) ; les imports automatiques (alertes
	 * e-mail) passent {@code false} pour ne jamais ouvrir de fenêtre sans que l'utilisateur l'ait demandé.
	 */
	public Imported fromUrl(String url, boolean allowBrowser) {
		java.net.URI uri = this.fetcher.checkUrl(url);
		if (allowBrowser && this.fetcher.allowsRestricted() && OfferPages.isRestrictedHost(uri.getHost())) {
			String target = normalizedRestrictedUrl(uri);
			return save(Source.URL, target, null, readInChrome(target));
		}
		return save(Source.URL, uri.toString(), null, this.fetcher.fetchText(url));
	}

	private static final java.util.regex.Pattern INDEED_SELECTED_JOB = java.util.regex.Pattern
		.compile("[?&]vjk=([0-9a-fA-F]+)");

	/** Une page de recherche Indeed qui désigne une annonce (vjk) devient le lien direct de cette annonce. */
	public static String normalizedRestrictedUrl(java.net.URI uri) {
		String host = uri.getHost().toLowerCase(java.util.Locale.ROOT);
		var selected = INDEED_SELECTED_JOB.matcher(uri.getRawQuery() == null ? "" : "?" + uri.getRawQuery());
		if ((host.equals("indeed.com") || host.contains("indeed.")) && !uri.getPath().startsWith("/viewjob")
				&& selected.find()) {
			return "https://" + uri.getHost() + "/viewjob?jk=" + selected.group(1);
		}
		return uri.toString();
	}

	// Laisse le temps de se connecter dans la fenêtre (code reçu par e-mail) avant que la lecture n'abandonne.
	static final java.time.Duration CHROME_READ_TIMEOUT = java.time.Duration.ofSeconds(270);

	/** Fait lire la page par le worker (Chrome visible) et attend le résultat ; en extrait le texte de l'annonce. */
	private String readInChrome(String url) {
		var task = this.tasks.enqueue("offer.fetch", java.util.Map.of("url", url, "waitSeconds", 240), 10,
				"offer-fetch-" + UUID.randomUUID()).task();
		long deadline = System.nanoTime() + CHROME_READ_TIMEOUT.toNanos();
		try {
			while (System.nanoTime() < deadline) {
				var current = this.tasks.get(task.id());
				switch (current.status()) {
					case DONE -> {
						var result = this.json.readTree(current.resultJson());
						if (!"OK".equals(result.path("status").asString(""))) {
							throw new InvalidOfferException(result.path("reason").asString("Chrome n'a pas pu lire la page.")
									+ " Si une vérification s'affiche dans la fenêtre d'ACIP, valide-la puis réessaie ; sinon colle le texte de l'offre.");
						}
						return OfferPages.extractText(result.path("html").asString(""),
								result.path("finalUrl").asString(url), this.json);
					}
					case DEAD -> throw new InvalidOfferException(
							"Chrome n'a pas pu lire la page (" + current.lastError() + ") : colle le texte de l'offre.");
					default -> {
					}
				}
				try {
					Thread.sleep(1000);
				}
				catch (InterruptedException ex) {
					Thread.currentThread().interrupt();
					throw new InvalidOfferException("Lecture interrompue.");
				}
			}
			throw new InvalidOfferException("Chrome n'a pas répondu en %d minutes : le worker tourne-t-il ? Sinon colle le texte de l'offre."
				.formatted(CHROME_READ_TIMEOUT.toMinutes()));
		}
		finally {
			this.tasks.cancelAndScrub(task.id(), null);
		}
	}

	/** Vérifie l'adresse d'une offre selon le réglage « sites restreints » de l'utilisateur. */
	public java.net.URI checkUrl(String url) {
		return this.fetcher.checkUrl(url);
	}

	public boolean allowsRestrictedSites() {
		return this.fetcher.allowsRestricted();
	}

	/** Offre collectée automatiquement (connecteur ou alerte e-mail) : texte déjà extrait, lien vers l'annonce. */
	public Imported fromDiscovery(Source source, String url, String text) {
		if (source != Source.CONNECTOR && source != Source.EMAIL) {
			throw new IllegalArgumentException("Source de collecte inattendue : " + source);
		}
		return save(source, url, null, text);
	}

	public Imported fromFile(String filename, byte[] content) {
		UploadReader.FileType type = this.reader.detectDocument(filename, content);
		return save(Source.FILE, null, filename, this.reader.readText(type, content));
	}

	/** Lecture réseau ou fichier hors transaction ; enregistrement et mise en file dans une seule transaction. */
	Imported save(Source source, String url, String filename, String rawText) {
		return this.transaction.execute(status -> saveInTransaction(source, url, filename, rawText));
	}

	private Imported saveInTransaction(Source source, String url, String filename, String rawText) {
		String text = UploadReader.clean(rawText == null ? "" : rawText);
		if (OfferPages.isRedirectPage(text)) {
			throw new InvalidOfferException(
					"Cette adresse mène à une page de redirection, pas à l'offre : ouvre-la et colle l'adresse finale.");
		}
		if (text.length() < OfferPages.MIN_TEXT_CHARS) {
			throw new InvalidOfferException(
					"Texte trop court pour être une offre (%d caractères) : colle le texte complet de l'annonce."
						.formatted(text.length()));
		}
		if (text.length() > MAX_TEXT_CHARS) {
			text = text.substring(0, MAX_TEXT_CHARS);
		}
		String sha = sha256(text);
		var existing = this.store.findBySha(sha);
		if (existing.isPresent()) {
			return new Imported(sync(existing.get()), false);
		}
		UUID id = UUID.randomUUID();
		this.store.insert(id, source, url, filename, text, sha);
		enqueue(id, text, 1);
		return new Imported(get(id), true);
	}

	/** Relance l'analyse (après un échec, ou quand le modèle ou la consigne ont changé). */
	@Transactional
	public JobOffer reanalyze(UUID id) {
		JobOffer offer = this.store.find(id).orElseThrow(() -> new OfferNotFoundException(id));
		if (offer.analysisTaskId() != null) {
			this.tasks.cancelAndScrub(offer.analysisTaskId(), "Remplacée par une nouvelle analyse");
		}
		enqueue(id, offer.rawText(), System.currentTimeMillis());
		return get(id);
	}

	public List<JobOffer> list() {
		return this.store.list().stream().map(this::sync).toList();
	}

	public JobOffer get(UUID id) {
		return sync(this.store.find(id).orElseThrow(() -> new OfferNotFoundException(id)));
	}

	public OfferAnalysis analysis(JobOffer offer) {
		return offer.analysisJson() == null ? null : this.json.readValue(offer.analysisJson(), OfferAnalysis.class);
	}

	@Transactional
	public void delete(UUID id) {
		JobOffer offer = this.store.find(id).orElseThrow(() -> new OfferNotFoundException(id));
		if (offer.analysisTaskId() != null) {
			this.tasks.cancelAndScrub(offer.analysisTaskId(), "Annulée : offre supprimée");
		}
		this.store.delete(id);
	}

	/** Les offres accessibles à un étudiant d'abord, les postes confirmés à la fin : tout est analysé, dans cet ordre. */
	static int analysisPriority(String text) {
		String title = text.strip().lines().findFirst().orElse("").toLowerCase(java.util.Locale.ROOT);
		if (title.matches(".*\\b(stage|stagiaire|alternan\\w+|apprenti\\w*|apprentice\\w*|intern|internship|junior)\\b.*")) {
			return 5;
		}
		return title.matches(".*(\\bsenior|\\bexpert|confirm|exp[ée]riment|\\barchitecte|\\blead\\b|\\bmanager\\b|\\bdirecteur|\\bchef de projet).*")
				? 3 : 4;
	}

	private void enqueue(UUID id, String text, long generation) {
		AiTask task = this.tasks
			.enqueue(ANALYZE_TASK_TYPE, Map.of("offerId", id.toString(), "text", text), analysisPriority(text),
					"offer-analyze-" + id + "-" + generation)
			.task();
		this.store.attachTask(id, task.id());
	}

	private JobOffer sync(JobOffer offer) {
		if (offer.status() != Status.ANALYZING || offer.analysisTaskId() == null) {
			return offer;
		}
		AiTask task = this.tasks.get(offer.analysisTaskId());
		if (task.status() == AiTaskStatus.DONE) {
			accept(offer, task);
		}
		else if (task.status() == AiTaskStatus.DEAD) {
			this.store.finish(offer.id(), task.id(), Status.FAILED, null, null, null, null,
					"L'analyse a échoué : " + task.lastError());
		}
		else {
			return offer;
		}
		return this.store.find(offer.id()).orElseThrow();
	}

	private void accept(JobOffer offer, AiTask task) {
		try {
			JsonNode result = this.json.readTree(task.resultJson());
			OfferAnalysis analysis = this.json.treeToValue(result.get("analysis"), OfferAnalysis.class);
			Set<ConstraintViolation<OfferAnalysis>> violations = this.validator.validate(analysis);
			if (!violations.isEmpty()) {
				ConstraintViolation<OfferAnalysis> first = violations.iterator().next();
				throw new IllegalStateException(first.getPropertyPath() + " " + first.getMessage());
			}
			this.store.finish(offer.id(), task.id(), Status.ANALYZED, this.json.writeValueAsString(analysis),
					analysis.title(), analysis.company(), analysis.location(), null);
		}
		catch (RuntimeException ex) {
			this.store.finish(offer.id(), task.id(), Status.FAILED, null, null, null, null,
					"Résultat d'analyse invalide : " + ex.getMessage());
		}
	}

	private static String sha256(String text) {
		try {
			return HexFormat.of()
				.formatHex(MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8)));
		}
		catch (NoSuchAlgorithmException ex) {
			throw new IllegalStateException(ex);
		}
	}

	public static class OfferNotFoundException extends RuntimeException {

		public OfferNotFoundException(UUID id) {
			super("Offre introuvable : " + id);
		}
	}
}
