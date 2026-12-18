package dev.acip.discovery;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** Entreprises suivies : CAC 40 (données de départ) et ajouts de l'utilisateur, avec leur site carrières. */
@RestController
@RequestMapping("/api/v1/companies")
class CompanyController {

	private static final Set<String> KINDS = Set.of("GREENHOUSE", "LEVER", "SMARTRECRUITERS");

	private final JdbcClient jdbc;

	CompanyController(JdbcClient jdbc) {
		this.jdbc = jdbc;
	}

	record CompanyInput(String name, String website, String careersUrl, String atsKind, String atsId, Boolean enabled) {
	}

	@GetMapping
	List<Map<String, Object>> list() {
		return this.jdbc.sql("""
				SELECT id, name, website, careers_url, ats_kind, ats_id, cac40, enabled, last_run_at, last_status, last_error
				FROM company ORDER BY cac40 DESC, name""").query().listOfRows();
	}

	@PostMapping
	ResponseEntity<?> add(@RequestBody CompanyInput in) {
		if (in.name() == null || in.name().isBlank()) {
			return bad("Nom d'entreprise requis.");
		}
		UUID id = UUID.randomUUID();
		int added = this.jdbc.sql("INSERT INTO company (id, name) VALUES (:id, :name) ON CONFLICT (name) DO NOTHING")
			.param("id", id)
			.param("name", in.name().strip())
			.update();
		if (added == 0) {
			return bad("Cette entreprise est déjà suivie.");
		}
		return update(id, in);
	}

	@PutMapping("/{id}")
	ResponseEntity<?> update(@PathVariable UUID id, @RequestBody CompanyInput in) {
		String kind = in.atsKind() == null || in.atsKind().isBlank() ? null : in.atsKind().strip().toUpperCase();
		String atsId = in.atsId() == null || in.atsId().isBlank() ? null : in.atsId().strip();
		if (kind != null && !KINDS.contains(kind)) {
			return bad("ATS non pris en charge : " + kind + " (Greenhouse, Lever ou SmartRecruiters).");
		}
		if ((kind == null) != (atsId == null)) {
			return bad("Renseigne à la fois le type d'ATS et son identifiant, ou aucun des deux.");
		}
		this.jdbc.sql("""
				UPDATE company SET website = :website, careers_url = :careers, ats_kind = :kind, ats_id = :ats,
				    enabled = coalesce(:enabled, enabled) WHERE id = :id""")
			.param("website", blank(in.website()))
			.param("careers", blank(in.careersUrl()))
			.param("kind", kind)
			.param("ats", atsId)
			.param("enabled", in.enabled())
			.param("id", id)
			.update();
		return ResponseEntity.noContent().build();
	}

	@DeleteMapping("/{id}")
	ResponseEntity<?> delete(@PathVariable UUID id) {
		int deleted = this.jdbc.sql("DELETE FROM company WHERE id = :id AND NOT cac40").param("id", id).update();
		return deleted == 1 ? ResponseEntity.noContent().build()
				: bad("Une entreprise du CAC 40 se désactive au lieu d'être supprimée.");
	}

	private static String blank(String v) {
		return v == null || v.isBlank() ? null : v.strip();
	}

	private static ResponseEntity<ProblemDetail> bad(String message) {
		return ResponseEntity.unprocessableContent().body(ProblemDetail.forStatusAndDetail(HttpStatus.UNPROCESSABLE_CONTENT, message));
	}
}
