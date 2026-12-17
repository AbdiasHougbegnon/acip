package dev.acip.offers.infrastructure;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import dev.acip.offers.domain.JobOffer;
import dev.acip.offers.domain.JobOffer.Source;
import dev.acip.offers.domain.JobOffer.Status;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/** Accès SQL aux offres. */
@Repository
public class JdbcOfferStore {

	private static final String COLUMNS = """
			id, source, url, original_filename, raw_text, title, company, location, status,
			analysis::text AS analysis, analysis_task_id, analysis_error, created_at""";

	private final JdbcClient jdbc;

	public JdbcOfferStore(JdbcClient jdbc) {
		this.jdbc = jdbc;
	}

	public Optional<JobOffer> findBySha(String sha256) {
		return this.jdbc.sql("SELECT " + COLUMNS + " FROM job_offer WHERE text_sha256 = :sha")
			.param("sha", sha256)
			.query(JdbcOfferStore::map)
			.optional();
	}

	public void insert(UUID id, Source source, String url, String filename, String text, String sha256) {
		this.jdbc.sql("""
				INSERT INTO job_offer (id, source, url, original_filename, raw_text, text_sha256, status)
				VALUES (:id, :source, :url, :filename, :text, :sha, 'ANALYZING')""")
			.param("id", id)
			.param("source", source.name())
			.param("url", url)
			.param("filename", filename)
			.param("text", text)
			.param("sha", sha256)
			.update();
	}

	public void attachTask(UUID id, UUID taskId) {
		this.jdbc.sql("""
				UPDATE job_offer SET analysis_task_id = :task, status = 'ANALYZING', analysis = NULL,
				    analysis_error = NULL, updated_at = now() WHERE id = :id""")
			.param("task", taskId)
			.param("id", id)
			.update();
	}

	/** Termine l'analyse si elle est encore en cours pour cette tâche. Renvoie false sinon. */
	public boolean finish(UUID id, UUID taskId, Status status, String analysisJson, String title, String company,
			String location, String error) {
		return this.jdbc.sql("""
				UPDATE job_offer SET status = :status, analysis = CAST(:analysis AS jsonb), title = :title,
				    company = :company, location = :location, analysis_error = :error, updated_at = now()
				WHERE id = :id AND analysis_task_id = :task AND status = 'ANALYZING'""")
			.param("status", status.name())
			.param("analysis", analysisJson)
			.param("title", title)
			.param("company", company)
			.param("location", location)
			.param("error", error)
			.param("id", id)
			.param("task", taskId)
			.update() == 1;
	}

	public List<JobOffer> list() {
		return this.jdbc.sql("SELECT " + COLUMNS + " FROM job_offer ORDER BY created_at DESC")
			.query(JdbcOfferStore::map)
			.list();
	}

	public Optional<JobOffer> find(UUID id) {
		return this.jdbc.sql("SELECT " + COLUMNS + " FROM job_offer WHERE id = :id")
			.param("id", id)
			.query(JdbcOfferStore::map)
			.optional();
	}

	public void delete(UUID id) {
		this.jdbc.sql("DELETE FROM job_offer WHERE id = :id").param("id", id).update();
	}

	private static JobOffer map(ResultSet rs, int row) throws SQLException {
		return new JobOffer(rs.getObject("id", UUID.class), Source.valueOf(rs.getString("source")), rs.getString("url"),
				rs.getString("original_filename"), rs.getString("raw_text"), rs.getString("title"),
				rs.getString("company"), rs.getString("location"), Status.valueOf(rs.getString("status")),
				rs.getString("analysis"), rs.getObject("analysis_task_id", UUID.class), rs.getString("analysis_error"),
				rs.getTimestamp("created_at").toInstant());
	}
}
