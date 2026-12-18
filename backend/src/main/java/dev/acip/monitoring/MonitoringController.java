package dev.acip.monitoring;

import java.util.LinkedHashMap;

import java.util.Map;
import java.util.UUID;

import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Observabilité des agents (§34) : tâches en attente, suspendues (réessai différé, par exemple faute de mémoire),
 * en cours, terminées, en erreur ; dernières exécutions avec modèle, version de consigne, durée, jetons et erreur ;
 * file des échecs et relance manuelle d'une tâche abandonnée.
 */
@RestController
@RequestMapping("/api/v1/monitoring")
class MonitoringController {

	private final JdbcClient jdbc;

	MonitoringController(JdbcClient jdbc) {
		this.jdbc = jdbc;
	}

	@GetMapping
	Map<String, Object> overview() {
		Map<String, Object> out = new LinkedHashMap<>();
		Map<String, Object> counts = new LinkedHashMap<>();
		counts.put("waiting", count("SELECT count(*) FROM ai_task WHERE status = 'PENDING' AND available_at <= now()"));
		counts.put("suspended", count("SELECT count(*) FROM ai_task WHERE status = 'PENDING' AND available_at > now()"));
		counts.put("running", count("SELECT count(*) FROM ai_task WHERE status = 'LEASED'"));
		counts.put("done24h", count("SELECT count(*) FROM ai_task WHERE status = 'DONE' AND completed_at > now() - interval '1 day'"));
		counts.put("dead", count("SELECT count(*) FROM ai_task WHERE status = 'DEAD' AND payload <> '{}'::jsonb"));
		out.put("counts", counts);
		out.put("lastWorkerActivity", this.jdbc.sql("SELECT max(finished_at) FROM agent_run").query(java.sql.Timestamp.class).optional()
			.map(t -> t == null ? null : t.toInstant().toString()).orElse(null));
		out.put("active", this.jdbc.sql("""
				SELECT id, type, attempts, max_attempts, lease_owner, lease_expires_at, available_at, last_error, created_at, status
				FROM ai_task WHERE status IN ('PENDING', 'LEASED') ORDER BY status DESC, priority DESC, created_at LIMIT 50""")
			.query().listOfRows());
		out.put("dead", this.jdbc.sql("""
				SELECT id, type, attempts, last_error, updated_at FROM ai_task
				WHERE status = 'DEAD' AND payload <> '{}'::jsonb ORDER BY updated_at DESC LIMIT 50""")
			.query().listOfRows());
		out.put("runs", this.jdbc.sql("""
				SELECT r.id, t.type, r.attempt, r.worker_id, r.status, r.model, r.prompt_version, r.started_at, r.finished_at,
				       r.duration_ms, r.prompt_tokens, r.output_tokens, r.error
				FROM agent_run r JOIN ai_task t ON t.id = r.task_id ORDER BY r.finished_at DESC LIMIT 50""")
			.query().listOfRows());
		out.put("byType", this.jdbc.sql("""
				SELECT t.type, count(*) AS runs, count(*) FILTER (WHERE r.status = 'FAILED') AS failed,
				       round(avg(r.duration_ms) FILTER (WHERE r.status = 'SUCCEEDED')) AS avg_ms,
				       sum(coalesce(r.prompt_tokens, 0) + coalesce(r.output_tokens, 0)) AS tokens
				FROM agent_run r JOIN ai_task t ON t.id = r.task_id
				WHERE r.finished_at > now() - interval '7 days' GROUP BY t.type ORDER BY t.type""")
			.query().listOfRows());
		return out;
	}

	/** Relance une tâche abandonnée (après correction de la cause : modèle installé, mémoire libérée…). */
	@PostMapping("/tasks/{id}/retry")
	ResponseEntity<?> retry(@PathVariable UUID id) {
		int updated = this.jdbc.sql("""
				UPDATE ai_task SET status = 'PENDING', attempts = 0, available_at = now(), last_error = NULL,
				    lease_owner = NULL, lease_token = NULL, lease_expires_at = NULL, updated_at = now()
				WHERE id = :id AND status = 'DEAD' AND payload <> '{}'::jsonb""")
			.param("id", id)
			.update();
		if (updated != 1) {
			return ResponseEntity.unprocessableContent()
				.body(ProblemDetail.forStatusAndDetail(HttpStatus.UNPROCESSABLE_CONTENT,
						"Seule une tâche abandonnée dont les données existent encore peut être relancée."));
		}
		return ResponseEntity.noContent().build();
	}

	private long count(String sql) {
		return this.jdbc.sql(sql).query(Long.class).single();
	}

}
