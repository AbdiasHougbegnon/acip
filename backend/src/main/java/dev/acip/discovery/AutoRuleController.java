package dev.acip.discovery;

import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

import dev.acip.discovery.AutoRules.InvalidRuleException;
import dev.acip.discovery.AutoRules.Rule;
import dev.acip.offers.domain.ContractKind;

import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** Réglage de la génération automatique : règles, celles qui s'appliquent aujourd'hui, et offres concernées. */
@RestController
@RequestMapping("/api/v1/auto-rules")
class AutoRuleController {

	private final AutoRules rules;

	private final JdbcClient jdbc;

	AutoRuleController(AutoRules rules, JdbcClient jdbc) {
		this.rules = rules;
		this.jdbc = jdbc;
	}

	record Overview(List<Rule> rules, List<UUID> active, long matching, long remaining) {
	}

	private record Offer(boolean allowed, boolean hasCv) {
	}

	@GetMapping
	Overview overview() {
		AutoRules.Active today = this.rules.active(LocalDate.now());
		List<Offer> offers = this.jdbc.sql("""
				SELECT o.company, o.title, o.raw_text, o.analysis->>'contractType' AS type,
				       EXISTS (SELECT 1 FROM cv_version v WHERE v.offer_id = o.id AND NOT v.lab) AS has_cv
				FROM job_offer o WHERE o.status = 'ANALYZED'""")
			.query((rs, i) -> new Offer(
					today.allows(ContractKind.of(rs.getString("type"), rs.getString("title"), rs.getString("raw_text")),
							rs.getString("company")),
					rs.getBoolean("has_cv")))
			.list();
		return new Overview(this.rules.list(), today.rules().stream().map(Rule::id).toList(),
				offers.stream().filter(Offer::allowed).count(),
				offers.stream().filter(o -> o.allowed() && !o.hasCv()).count());
	}

	@PostMapping
	Rule add(@RequestBody Rule rule) {
		return this.rules.save(null, rule);
	}

	@PutMapping("/{id}")
	Rule update(@PathVariable UUID id, @RequestBody Rule rule) {
		return this.rules.save(id, rule);
	}

	@DeleteMapping("/{id}")
	void delete(@PathVariable UUID id) {
		this.rules.delete(id);
	}

	@ExceptionHandler(InvalidRuleException.class)
	ProblemDetail invalid(InvalidRuleException ex) {
		return ProblemDetail.forStatusAndDetail(HttpStatus.UNPROCESSABLE_CONTENT, ex.getMessage());
	}
}
