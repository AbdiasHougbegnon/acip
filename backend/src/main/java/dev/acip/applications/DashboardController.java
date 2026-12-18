package dev.acip.applications;

import java.util.LinkedHashMap;
import java.util.Map;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

/** Tableau de bord : compteurs calculés directement depuis la base, sans cache ni valeur estimée. */
@RestController
class DashboardController {

	private final JdbcClient jdbc;

	DashboardController(JdbcClient jdbc) {
		this.jdbc = jdbc;
	}

	@GetMapping("/api/v1/dashboard")
	Map<String, Object> dashboard() {
		Map<String, Object> counts = new LinkedHashMap<>();
		counts.put("offers", count("SELECT count(*) FROM job_offer"));
		counts.put("internships", count("SELECT count(*) FROM job_offer WHERE analysis->>'contractType' = 'STAGE'"));
		counts.put("apprenticeships", count("SELECT count(*) FROM job_offer WHERE analysis->>'contractType' = 'ALTERNANCE'"));
		counts.put("jobs", count("SELECT count(*) FROM job_offer WHERE analysis->>'contractType' IN ('CDI', 'CDD', 'EMPLOI')"));
		counts.put("relevant", count("SELECT count(*) FROM offer_match WHERE status = 'DONE' AND priority IN ('HAUTE', 'MOYENNE')"));
		counts.put("dossiers", count("SELECT count(DISTINCT offer_id) FROM cv_version WHERE status IN ('READY', 'BLOCKED')"));
		counts.put("inProgress", count("SELECT count(*) FROM cv_version WHERE status IN ('GENERATING', 'EVALUATING', 'OPTIMIZING')"));
		counts.put("pendingApprovals", count("SELECT count(*) FROM application WHERE status IN ('PENDING_APPROVAL', 'ON_HOLD')"));
		counts.put("approved", count("SELECT count(*) FROM application WHERE status = 'APPROVED'"));
		counts.put("submitted", count("SELECT count(*) FROM application WHERE submitted_at IS NOT NULL"));
		counts.put("interviews", count("SELECT count(*) FROM application WHERE status = 'INTERVIEW'"));
		counts.put("responses", count("SELECT count(*) FROM application WHERE status IN ('REPLIED', 'INTERVIEW', 'CLOSED')"));
		counts.put("aiQueue", count("SELECT count(*) FROM ai_task WHERE status IN ('PENDING', 'LEASED')"));
		return counts;
	}

	private long count(String sql) {
		return this.jdbc.sql(sql).query(Long.class).single();
	}
}
