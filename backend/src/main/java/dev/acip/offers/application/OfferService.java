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
		return save(Source.URL, OfferPages.checkUrl(url).toString(), null, this.fetcher.fetchText(url));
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

	private void enqueue(UUID id, String text, long generation) {
		AiTask task = this.tasks
			.enqueue(ANALYZE_TASK_TYPE, Map.of("offerId", id.toString(), "text", text), 5,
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
