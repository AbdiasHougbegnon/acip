package dev.acip.applications;

import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.Map;

import dev.acip.offers.domain.ContractKind;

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
		Map<ContractKind, Long> offers = byContract("SELECT analysis->>'contractType' AS type, title, raw_text FROM job_offer");
		Map<ContractKind, Long> toValidate = byContract("""
				SELECT o.analysis->>'contractType' AS type, o.title, o.raw_text
				FROM application a JOIN job_offer o ON o.id = a.offer_id WHERE a.status IN ('PENDING_APPROVAL', 'ON_HOLD')""");
		counts.put("internships", offers.get(ContractKind.STAGE));
		counts.put("apprenticeships", offers.get(ContractKind.ALTERNANCE));
		counts.put("jobs", jobs(offers));
		counts.put("permanent", offers.get(ContractKind.CDI));
		counts.put("fixedTerm", offers.get(ContractKind.CDD));
		counts.put("internshipsToValidate", toValidate.get(ContractKind.STAGE));
		counts.put("apprenticeshipsToValidate", toValidate.get(ContractKind.ALTERNANCE));
		counts.put("jobsToValidate", jobs(toValidate));
		counts.put("relevant", count("SELECT count(*) FROM offer_match WHERE status = 'DONE' AND priority IN ('HAUTE', 'MOYENNE')"));
		counts.put("dossiers", count("SELECT count(DISTINCT offer_id) FROM cv_version WHERE status = 'READY'"));
		counts.put("inProgress", count("SELECT count(*) FROM cv_version WHERE status IN ('GENERATING', 'EVALUATING', 'OPTIMIZING')"));
		counts.put("pendingApprovals", count("SELECT count(*) FROM application WHERE status IN ('PENDING_APPROVAL', 'ON_HOLD')"));
		counts.put("approved", count("SELECT count(*) FROM application WHERE status = 'APPROVED'"));
		counts.put("submitted", count("SELECT count(*) FROM application WHERE submitted_at IS NOT NULL"));
		counts.put("interviews", count("SELECT count(*) FROM application WHERE status = 'INTERVIEW'"));
		counts.put("responses", count("SELECT count(*) FROM application WHERE status IN ('REPLIED', 'INTERVIEW', 'CLOSED')"));
		counts.put("aiQueue", count("SELECT count(*) FROM ai_task WHERE status IN ('PENDING', 'LEASED')"));
		return counts;
	}

	private Map<ContractKind, Long> byContract(String sql) {
		Map<ContractKind, Long> totals = new EnumMap<>(ContractKind.class);
		for (ContractKind kind : ContractKind.values()) {
			totals.put(kind, 0L);
		}
		this.jdbc.sql(sql)
			.query((rs, i) -> ContractKind.of(rs.getString("type"), rs.getString("title"), rs.getString("raw_text")))
			.list()
			.forEach(kind -> totals.merge(kind, 1L, Long::sum));
		return totals;
	}

	private static long jobs(Map<ContractKind, Long> totals) {
		return totals.entrySet().stream().filter(e -> e.getKey().isJob()).mapToLong(Map.Entry::getValue).sum();
	}

	private long count(String sql) {
		return this.jdbc.sql(sql).query(Long.class).single();
	}
}
