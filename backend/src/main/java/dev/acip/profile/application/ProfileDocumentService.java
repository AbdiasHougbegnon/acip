package dev.acip.profile.application;

import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import dev.acip.aitasks.application.AiTaskService;
import dev.acip.aitasks.domain.AiTask;
import dev.acip.aitasks.domain.AiTaskStatus;
import dev.acip.profile.application.UploadReader.FileType;
import dev.acip.profile.domain.ProfileData;
import dev.acip.profile.domain.ProfileData.Origin;
import dev.acip.profile.domain.ProfileDocument;
import dev.acip.profile.domain.ProfileDocument.DocumentKind;
import dev.acip.profile.domain.ProfileDocument.ExtractionStatus;
import dev.acip.profile.infrastructure.FileStorage;
import dev.acip.profile.infrastructure.JdbcProfileStore;
import jakarta.validation.ConstraintViolation;
import jakarta.validation.Validator;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/**
 * Documents du profil : téléversement versionné, version active, suppression, et extraction du profil par le
 * worker IA (tâche {@code profile.extract}). Le texte du document ne quitte jamais la machine.
 */
@Service
public class ProfileDocumentService {

	public static final String EXTRACT_TASK_TYPE = "profile.extract";

	private final JdbcProfileStore store;

	private final FileStorage files;

	private final UploadReader reader;

	private final AiTaskService tasks;

	private final JsonMapper json;

	private final Validator validator;

	private final ProfileService profiles;

	public ProfileDocumentService(JdbcProfileStore store, FileStorage files, UploadReader reader, AiTaskService tasks,
			JsonMapper json, Validator validator, ProfileService profiles) {
		this.profiles = profiles;
		this.store = store;
		this.files = files;
		this.reader = reader;
		this.tasks = tasks;
		this.json = json;
		this.validator = validator;
	}

	/** Brouillon extrait d'un document, à relire par l'utilisateur avant de l'intégrer au profil. */
	public record Extraction(ExtractionStatus status, String error, ProfileData draft, List<String> questions) {
	}

	@Transactional
	public ProfileDocument upload(DocumentKind kind, String filename, byte[] content) {
		FileType type = kind == DocumentKind.PHOTO ? this.reader.detectPhoto(content)
				: this.reader.detectDocument(filename, content);
		String text = null;
		ExtractionStatus status = null;
		String error = null;
		if (kind == DocumentKind.SOURCE) {
			text = this.reader.readText(type, content);
			if (text.isBlank()) {
				status = ExtractionStatus.FAILED;
				error = "Aucun texte lisible (document scanné ?) : envoie un PDF texte, un DOCX ou un TXT.";
				text = null;
			}
			else {
				status = ExtractionStatus.PENDING;
			}
		}
		UUID id = UUID.randomUUID();
		String storageName = id + "." + type.extension;
		this.files.write(storageName, content);
		deleteFileOnRollback(storageName);
		this.store.deactivateAll(kind);
		this.store.insertDocument(id, kind, this.store.nextVersion(kind), safeName(filename), type.mediaType,
				content.length, sha256(content), storageName, text, status, error);
		if (status == ExtractionStatus.PENDING) {
			// Le nom déjà enregistré est transmis pour être masqué avant l'envoi au modèle (avec e-mail, téléphone,
			// liens et adresse, que le worker repère lui-même).
			ProfileData.Identity identity = this.profiles.get().data().identity();
			List<String> knownNames = java.util.stream.Stream.of(identity.firstName(), identity.lastName())
				.map(n -> n == null ? "" : n)
				.toList();
			AiTask task = this.tasks
				.enqueue(EXTRACT_TASK_TYPE, Map.of("documentId", id.toString(), "text", text, "knownNames", knownNames),
						10, "profile-extract-" + id)
				.task();
			this.store.attachExtractionTask(id, task.id());
		}
		return get(id);
	}

	public List<ProfileDocument> list(DocumentKind kind) {
		return this.store.listDocuments(kind).stream().map(this::sync).toList();
	}

	public ProfileDocument get(UUID id) {
		return sync(this.store.findDocument(id).orElseThrow(() -> new ProfileExceptions.DocumentNotFound(id)));
	}

	public ProfileDocument activePhoto() {
		return this.store.findActive(DocumentKind.PHOTO).orElseThrow(() -> new ProfileExceptions.DocumentNotFound(null));
	}

	public byte[] content(ProfileDocument document) {
		return this.files.read(document.storageName());
	}

	@Transactional
	public ProfileDocument activate(UUID id) {
		ProfileDocument document = get(id);
		this.store.deactivateAll(document.kind());
		this.store.activate(id);
		return get(id);
	}

	/**
	 * Supprime une version : fichier, texte extrait, brouillon, questions, et données de la tâche IA. Si c'était la
	 * version active, la plus récente des versions restantes devient active. Le profil déjà enregistré n'est pas
	 * modifié : il contient tes informations validées, pas le document.
	 */
	@Transactional
	public void delete(UUID id) {
		ProfileDocument document = this.store.findDocument(id)
			.orElseThrow(() -> new ProfileExceptions.DocumentNotFound(id));
		if (document.extractionTaskId() != null) {
			this.tasks.cancelAndScrub(document.extractionTaskId(), "Annulée : document supprimé par l'utilisateur");
		}
		this.store.deleteDocument(id);
		if (document.active()) {
			this.store.listDocuments(document.kind()).stream().findFirst().ifPresent(next -> this.store.activate(next.id()));
		}
		deleteFileAfterCommit(document.storageName());
	}

	public Extraction extraction(UUID id) {
		ProfileDocument document = get(id);
		if (document.kind() != DocumentKind.SOURCE) {
			throw new ProfileExceptions.DocumentNotFound(id);
		}
		if (document.extractionStatus() != ExtractionStatus.DONE) {
			return new Extraction(document.extractionStatus(), document.extractionError(), null, List.of());
		}
		JsonNode result = this.json.readTree(document.extractionResultJson());
		ProfileData draft = this.json.treeToValue(result.get("profile"), ProfileData.class);
		List<String> questions = result.has("questions")
				? this.json.treeToValue(result.get("questions"), this.json.getTypeFactory()
					.constructCollectionType(List.class, String.class))
				: List.of();
		return new Extraction(ExtractionStatus.DONE, null, draft, questions);
	}

	public List<JdbcProfileStore.StoredQuestion> questions() {
		return this.store.listQuestions();
	}

	public boolean updateQuestion(UUID id, String status) {
		return this.store.updateQuestionStatus(id, status);
	}

	/** Reporte sur le document l'état de sa tâche d'extraction, une fois celle-ci terminée. */
	private ProfileDocument sync(ProfileDocument document) {
		if (document.extractionStatus() != ExtractionStatus.PENDING || document.extractionTaskId() == null) {
			return document;
		}
		AiTask task = this.tasks.get(document.extractionTaskId());
		if (task.status() == AiTaskStatus.DONE) {
			acceptResult(document, task);
		}
		else if (task.status() == AiTaskStatus.DEAD) {
			this.store.finishExtraction(document.id(), ExtractionStatus.FAILED, null,
					"L'extraction a échoué : " + task.lastError());
		}
		else {
			return document;
		}
		return this.store.findDocument(document.id()).orElseThrow();
	}

	private void acceptResult(ProfileDocument document, AiTask task) {
		try {
			JsonNode result = this.json.readTree(task.resultJson());
			ProfileData raw = this.json.treeToValue(result.get("profile"), ProfileData.class);
			ProfileData draft = ProfileService.prepare(raw, Origin.document(document.id()));
			Set<ConstraintViolation<ProfileData>> violations = this.validator.validate(draft);
			if (!violations.isEmpty()) {
				ConstraintViolation<ProfileData> first = violations.iterator().next();
				throw new IllegalStateException(first.getPropertyPath() + " " + first.getMessage());
			}
			List<String> questions = result.has("questions")
					? this.json.treeToValue(result.get("questions"),
							this.json.getTypeFactory().constructCollectionType(List.class, String.class))
					: List.of();
			List<String> kept = questions.stream()
				.filter(q -> q != null && !q.isBlank())
				.map(q -> q.length() > 500 ? q.substring(0, 500) : q)
				.limit(20)
				.toList();
			String stored = this.json
				.writeValueAsString(Map.of("profile", draft, "questions", kept));
			if (this.store.finishExtraction(document.id(), ExtractionStatus.DONE, stored, null)) {
				kept.forEach(q -> this.store.insertQuestion(document.id(), q));
			}
		}
		catch (RuntimeException ex) {
			this.store.finishExtraction(document.id(), ExtractionStatus.FAILED, null,
					"Résultat d'extraction invalide : " + ex.getMessage());
		}
	}

	private void deleteFileOnRollback(String storageName) {
		if (TransactionSynchronizationManager.isSynchronizationActive()) {
			TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
				@Override
				public void afterCompletion(int status) {
					if (status != STATUS_COMMITTED) {
						ProfileDocumentService.this.files.delete(storageName);
					}
				}
			});
		}
	}

	private void deleteFileAfterCommit(String storageName) {
		if (TransactionSynchronizationManager.isSynchronizationActive()) {
			TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
				@Override
				public void afterCommit() {
					ProfileDocumentService.this.files.delete(storageName);
				}
			});
		}
		else {
			this.files.delete(storageName);
		}
	}

	private static String safeName(String filename) {
		String name = filename == null ? "document" : filename.replaceAll("[\\\\/:*?\"<>|\\p{Cc}]", "_").strip();
		return name.isEmpty() ? "document" : (name.length() > 200 ? name.substring(0, 200) : name);
	}

	private static String sha256(byte[] content) {
		try {
			return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(content));
		}
		catch (NoSuchAlgorithmException ex) {
			throw new IllegalStateException(ex);
		}
	}
}
