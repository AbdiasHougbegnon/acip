package dev.acip.aitasks.infrastructure;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.Collection;
import java.util.Optional;
import java.util.UUID;

import dev.acip.aitasks.domain.AiTask;
import dev.acip.aitasks.domain.AiTaskStatus;
import dev.acip.aitasks.domain.RunMetadata;

import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/**
 * Accès SQL à la file des tâches IA. Toute la concurrence repose sur PostgreSQL :
 * {@code FOR UPDATE SKIP LOCKED} pour le bail, et un jeton de bail exigé pour toute écriture du worker.
 */
@Repository
public class JdbcAiTaskStore {

	private static final RowMapper<AiTask> MAPPER = JdbcAiTaskStore::map;

	private final JdbcClient jdbc;

	public JdbcAiTaskStore(JdbcClient jdbc) {
		this.jdbc = jdbc;
	}

	/** Insère la tâche si sa clé d'idempotence est nouvelle. Renvoie vrai si elle a été créée. */
	public boolean insertIfAbsent(UUID id, String type, int priority, String idempotencyKey, String payloadJson,
			int maxAttempts) {
		int rows = this.jdbc.sql("""
				INSERT INTO ai_task (id, type, status, priority, idempotency_key, payload, max_attempts)
				VALUES (:id, :type, 'PENDING', :priority, :key, CAST(:payload AS jsonb), :maxAttempts)
				ON CONFLICT (idempotency_key) DO NOTHING
				""")
			.param("id", id)
			.param("type", type)
			.param("priority", priority)
			.param("key", idempotencyKey)
			.param("payload", payloadJson)
			.param("maxAttempts", maxAttempts)
			.update();
		return rows == 1;
	}

	public Optional<AiTask> findById(UUID id) {
		return this.jdbc.sql("SELECT * FROM ai_task WHERE id = :id").param("id", id).query(MAPPER).optional();
	}

	public Optional<AiTask> findByIdempotencyKey(String key) {
		return this.jdbc.sql("SELECT * FROM ai_task WHERE idempotency_key = :key")
			.param("key", key)
			.query(MAPPER)
			.optional();
	}

	/** Prend la tâche prête la plus prioritaire parmi les types demandés, sans jamais bloquer un autre worker. */
	public Optional<AiTask> lease(String workerId, Collection<String> types, Duration leaseDuration) {
		return this.jdbc.sql("""
				UPDATE ai_task t
				   SET status = 'LEASED',
				       lease_owner = :owner,
				       lease_token = :token,
				       lease_expires_at = now() + CAST(:secs AS double precision) * interval '1 second',
				       attempts = t.attempts + 1,
				       updated_at = now()
				 WHERE t.id = (SELECT id FROM ai_task
				                WHERE status = 'PENDING' AND available_at <= now() AND type IN (:types)
				                ORDER BY priority DESC, created_at
				                FOR UPDATE SKIP LOCKED
				                LIMIT 1)
				RETURNING t.*
				""")
			.param("owner", workerId)
			.param("token", UUID.randomUUID())
			.param("secs", leaseDuration.toSeconds())
			.param("types", types)
			.query(MAPPER)
			.optional();
	}

	public boolean heartbeat(UUID id, UUID leaseToken, Duration leaseDuration) {
		return this.jdbc.sql("""
				UPDATE ai_task
				   SET lease_expires_at = now() + CAST(:secs AS double precision) * interval '1 second',
				       updated_at = now()
				 WHERE id = :id AND lease_token = :token AND status = 'LEASED' AND lease_expires_at > now()
				""")
			.param("secs", leaseDuration.toSeconds())
			.param("id", id)
			.param("token", leaseToken)
			.update() == 1;
	}

	/** Enregistre le résultat si le bail est encore valide. Renvoie la tâche terminée, ou vide si le bail est perdu. */
	public Optional<AiTask> complete(UUID id, UUID leaseToken, String resultJson) {
		return this.jdbc.sql("""
				UPDATE ai_task
				   SET status = 'DONE',
				       result = CAST(:result AS jsonb),
				       lease_token = NULL,
				       lease_expires_at = NULL,
				       completed_at = now(),
				       updated_at = now()
				 WHERE id = :id AND lease_token = :token AND status = 'LEASED' AND lease_expires_at > now()
				RETURNING *
				""")
			.param("result", resultJson)
			.param("id", id)
			.param("token", leaseToken)
			.query(MAPPER)
			.optional();
	}

	/**
	 * Échec d'une tentative. Réessai différé (1 min, 5 min, 30 min, puis 2 h) tant que le maximum n'est pas atteint
	 * et que l'erreur est réessayable ; sinon la tâche passe en file des échecs (DEAD).
	 */
	public Optional<AiTask> fail(UUID id, UUID leaseToken, String error, boolean retryable) {
		return this.jdbc.sql("""
				UPDATE ai_task
				   SET status = CASE WHEN :retryable AND attempts < max_attempts THEN 'PENDING' ELSE 'DEAD' END,
				       available_at = now() + (CASE attempts WHEN 1 THEN 60 WHEN 2 THEN 300 WHEN 3 THEN 1800
				                                ELSE 7200 END) * interval '1 second',
				       last_error = :error,
				       lease_token = NULL,
				       lease_expires_at = NULL,
				       updated_at = now()
				 WHERE id = :id AND lease_token = :token AND status = 'LEASED'
				RETURNING *
				""")
			.param("retryable", retryable)
			.param("error", error)
			.param("id", id)
			.param("token", leaseToken)
			.query(MAPPER)
			.optional();
	}

	/** Rend la tâche sans consommer de tentative (ex. mémoire insuffisante pour charger le modèle). */
	public boolean release(UUID id, UUID leaseToken, int delaySeconds, String reason) {
		return this.jdbc.sql("""
				UPDATE ai_task
				   SET status = 'PENDING',
				       attempts = attempts - 1,
				       available_at = now() + CAST(:secs AS double precision) * interval '1 second',
				       last_error = :reason,
				       lease_token = NULL,
				       lease_expires_at = NULL,
				       updated_at = now()
				 WHERE id = :id AND lease_token = :token AND status = 'LEASED'
				""")
			.param("secs", delaySeconds)
			.param("reason", reason)
			.param("id", id)
			.param("token", leaseToken)
			.update() == 1;
	}

	/**
	 * Annule une tâche qui n'est pas terminée et efface ses données (payload, résultat) : utilisé quand
	 * l'utilisateur supprime le document dont la tâche porte le texte. Un worker en cours perd son bail.
	 */
	public void cancelAndScrub(UUID id, String reason) {
		this.jdbc.sql("""
				UPDATE ai_task
				   SET status = CASE WHEN status IN ('PENDING', 'LEASED') THEN 'DEAD' ELSE status END,
				       last_error = CASE WHEN status IN ('PENDING', 'LEASED') THEN :reason ELSE NULL END,
				       payload = '{}'::jsonb,
				       result = NULL,
				       lease_token = NULL,
				       lease_expires_at = NULL,
				       updated_at = now()
				 WHERE id = :id
				""")
			.param("reason", reason)
			.param("id", id)
			.update();
	}

	/** Remet en file les tâches dont le bail a expiré et trace chaque tentative perdue. Renvoie leur nombre. */
	public int reapExpiredLeases() {
		return this.jdbc.sql("""
				WITH reaped AS (
				    UPDATE ai_task
				       SET status = CASE WHEN attempts < max_attempts THEN 'PENDING' ELSE 'DEAD' END,
				           last_error = 'Bail expiré : worker arrêté ou bloqué',
				           lease_token = NULL,
				           lease_expires_at = NULL,
				           available_at = now(),
				           updated_at = now()
				     WHERE status = 'LEASED' AND lease_expires_at < now()
				    RETURNING id, attempts, lease_owner
				)
				INSERT INTO agent_run (id, task_id, attempt, worker_id, status, error)
				SELECT gen_random_uuid(), id, attempts, coalesce(lease_owner, 'inconnu'), 'FAILED', 'Bail expiré'
				  FROM reaped
				""")
			.update();
	}

	public void insertRun(AiTask task, String status, RunMetadata run, String error) {
		this.jdbc.sql("""
				INSERT INTO agent_run (id, task_id, attempt, worker_id, status, model, model_digest, prompt_version,
				                       started_at, duration_ms, prompt_tokens, output_tokens, error)
				VALUES (:id, :taskId, :attempt, :workerId, :status, :model, :digest, :promptVersion,
				        :startedAt, :durationMs, :promptTokens, :outputTokens, :error)
				""")
			.param("id", UUID.randomUUID())
			.param("taskId", task.id())
			.param("attempt", task.attempts())
			.param("workerId", task.leaseOwner() == null ? "inconnu" : task.leaseOwner())
			.param("status", status)
			.param("model", run == null ? null : run.model())
			.param("digest", run == null ? null : run.modelDigest())
			.param("promptVersion", run == null ? null : run.promptVersion())
			.param("startedAt", run == null || run.startedAt() == null ? null
					: OffsetDateTime.ofInstant(run.startedAt(), java.time.ZoneOffset.UTC))
			.param("durationMs", run == null ? null : run.durationMs())
			.param("promptTokens", run == null ? null : run.promptTokens())
			.param("outputTokens", run == null ? null : run.outputTokens())
			.param("error", error)
			.update();
	}

	private static AiTask map(ResultSet rs, int rowNum) throws SQLException {
		return new AiTask(
				rs.getObject("id", UUID.class),
				rs.getString("type"),
				AiTaskStatus.valueOf(rs.getString("status")),
				rs.getInt("priority"),
				rs.getString("idempotency_key"),
				rs.getString("payload"),
				rs.getString("result"),
				rs.getInt("attempts"),
				rs.getInt("max_attempts"),
				rs.getString("lease_owner"),
				rs.getObject("lease_token", UUID.class),
				instant(rs, "lease_expires_at"),
				instant(rs, "available_at"),
				rs.getString("last_error"),
				instant(rs, "created_at"),
				instant(rs, "completed_at"));
	}

	private static Instant instant(ResultSet rs, String column) throws SQLException {
		OffsetDateTime value = rs.getObject(column, OffsetDateTime.class);
		return value == null ? null : value.toInstant();
	}
}
