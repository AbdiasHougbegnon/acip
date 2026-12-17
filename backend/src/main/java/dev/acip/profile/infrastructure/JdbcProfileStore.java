package dev.acip.profile.infrastructure;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import dev.acip.profile.domain.ProfileDocument;
import dev.acip.profile.domain.ProfileDocument.DocumentKind;
import dev.acip.profile.domain.ProfileDocument.ExtractionStatus;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/** Accès SQL au profil, à ses documents et à ses questions. */
@Repository
public class JdbcProfileStore {

	private static final String DOCUMENT_COLUMNS = """
			id, kind, version, original_filename, media_type, size_bytes, sha256, storage_name, active,
			uploaded_at, extraction_status, extraction_task_id, extraction_result::text AS extraction_result,
			extraction_error""";

	private final JdbcClient jdbc;

	public JdbcProfileStore(JdbcClient jdbc) {
		this.jdbc = jdbc;
	}

	// --- Profil ---

	public record StoredProfile(String dataJson, int version) {
	}

	public Optional<StoredProfile> findProfile() {
		return this.jdbc.sql("SELECT data::text AS data, version FROM profile WHERE id = 1")
			.query((rs, i) -> new StoredProfile(rs.getString("data"), rs.getInt("version")))
			.optional();
	}

	/** Enregistre si la version attendue est la version en base. Renvoie la nouvelle version, ou -1. */
	public int saveProfile(String dataJson, int expectedVersion) {
		if (expectedVersion == 0) {
			int inserted = this.jdbc
				.sql("INSERT INTO profile (id, data, version) VALUES (1, CAST(:data AS jsonb), 1) ON CONFLICT (id) DO NOTHING")
				.param("data", dataJson)
				.update();
			if (inserted == 1) {
				return 1;
			}
		}
		return this.jdbc.sql("""
				UPDATE profile SET data = CAST(:data AS jsonb), version = version + 1, updated_at = now()
				WHERE id = 1 AND version = :expected RETURNING version""")
			.param("data", dataJson)
			.param("expected", expectedVersion)
			.query(Integer.class)
			.optional()
			.orElse(-1);
	}

	// --- Documents ---

	public int nextVersion(DocumentKind kind) {
		return this.jdbc.sql("SELECT coalesce(max(version), 0) + 1 FROM profile_document WHERE kind = :kind")
			.param("kind", kind.name())
			.query(Integer.class)
			.single();
	}

	public void deactivateAll(DocumentKind kind) {
		this.jdbc.sql("UPDATE profile_document SET active = false WHERE kind = :kind AND active")
			.param("kind", kind.name())
			.update();
	}

	public void insertDocument(UUID id, DocumentKind kind, int version, String filename, String mediaType, long size,
			String sha256, String storageName, String extractedText, ExtractionStatus status, String error) {
		this.jdbc.sql("""
				INSERT INTO profile_document (id, kind, version, original_filename, media_type, size_bytes, sha256,
				    storage_name, active, extracted_text, extraction_status, extraction_error)
				VALUES (:id, :kind, :version, :filename, :mediaType, :size, :sha256, :storageName, true,
				    :text, :status, :error)""")
			.param("id", id)
			.param("kind", kind.name())
			.param("version", version)
			.param("filename", filename)
			.param("mediaType", mediaType)
			.param("size", size)
			.param("sha256", sha256)
			.param("storageName", storageName)
			.param("text", extractedText)
			.param("status", status == null ? null : status.name())
			.param("error", error)
			.update();
	}

	public void attachExtractionTask(UUID documentId, UUID taskId) {
		this.jdbc.sql("UPDATE profile_document SET extraction_task_id = :task WHERE id = :id")
			.param("task", taskId)
			.param("id", documentId)
			.update();
	}

	/** Termine l'extraction si elle est encore en cours. Renvoie false si un autre appel l'a déjà terminée. */
	public boolean finishExtraction(UUID documentId, ExtractionStatus status, String resultJson, String error) {
		return this.jdbc.sql("""
				UPDATE profile_document
				SET extraction_status = :status, extraction_result = CAST(:result AS jsonb), extraction_error = :error
				WHERE id = :id AND extraction_status = 'PENDING'""")
			.param("status", status.name())
			.param("result", resultJson)
			.param("error", error)
			.param("id", documentId)
			.update() == 1;
	}

	public List<ProfileDocument> listDocuments(DocumentKind kind) {
		return this.jdbc.sql("SELECT " + DOCUMENT_COLUMNS + " FROM profile_document WHERE kind = :kind ORDER BY version DESC")
			.param("kind", kind.name())
			.query(JdbcProfileStore::mapDocument)
			.list();
	}

	public Optional<ProfileDocument> findDocument(UUID id) {
		return this.jdbc.sql("SELECT " + DOCUMENT_COLUMNS + " FROM profile_document WHERE id = :id")
			.param("id", id)
			.query(JdbcProfileStore::mapDocument)
			.optional();
	}

	public Optional<ProfileDocument> findActive(DocumentKind kind) {
		return this.jdbc.sql("SELECT " + DOCUMENT_COLUMNS + " FROM profile_document WHERE kind = :kind AND active")
			.param("kind", kind.name())
			.query(JdbcProfileStore::mapDocument)
			.optional();
	}

	public void activate(UUID id) {
		this.jdbc.sql("UPDATE profile_document SET active = true WHERE id = :id").param("id", id).update();
	}

	public void deleteDocument(UUID id) {
		this.jdbc.sql("DELETE FROM profile_document WHERE id = :id").param("id", id).update();
	}

	// --- Questions ---

	public record StoredQuestion(UUID id, UUID documentId, String question, String status) {
	}

	public void insertQuestion(UUID documentId, String question) {
		this.jdbc.sql("INSERT INTO profile_question (id, document_id, question) VALUES (:id, :doc, :question)")
			.param("id", UUID.randomUUID())
			.param("doc", documentId)
			.param("question", question)
			.update();
	}

	public List<StoredQuestion> listQuestions() {
		return this.jdbc.sql("SELECT id, document_id, question, status FROM profile_question ORDER BY created_at")
			.query((rs, i) -> new StoredQuestion(rs.getObject("id", UUID.class), rs.getObject("document_id", UUID.class),
					rs.getString("question"), rs.getString("status")))
			.list();
	}

	public boolean updateQuestionStatus(UUID id, String status) {
		return this.jdbc.sql("UPDATE profile_question SET status = :status, updated_at = now() WHERE id = :id")
			.param("status", status)
			.param("id", id)
			.update() == 1;
	}

	private static ProfileDocument mapDocument(ResultSet rs, int rowNum) throws SQLException {
		String status = rs.getString("extraction_status");
		Timestamp uploaded = rs.getTimestamp("uploaded_at");
		return new ProfileDocument(rs.getObject("id", UUID.class), DocumentKind.valueOf(rs.getString("kind")),
				rs.getInt("version"), rs.getString("original_filename"), rs.getString("media_type"),
				rs.getLong("size_bytes"), rs.getString("sha256"), rs.getString("storage_name"), rs.getBoolean("active"),
				uploaded.toInstant(), status == null ? null : ExtractionStatus.valueOf(status),
				rs.getObject("extraction_task_id", UUID.class), rs.getString("extraction_result"),
				rs.getString("extraction_error"));
	}
}
