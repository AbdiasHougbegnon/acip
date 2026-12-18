package dev.acip.applications;

import java.util.List;
import java.util.Map;
import java.util.UUID;

import dev.acip.TestcontainersConfiguration;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.SpringBootTest.WebEnvironment;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.web.client.RestClient;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Candidatures : un dossier prêt ouvre une demande d'approbation avec délai ; sans réponse elle expire (jamais
 * d'envoi implicite) ; l'approbation fige les documents ; une offre n'est envoyée qu'une fois.
 */
@Import(TestcontainersConfiguration.class)
@SpringBootTest(webEnvironment = WebEnvironment.RANDOM_PORT,
		properties = { "acip.approval.interval-ms=3600000", "acip.cv.advance-interval-ms=3600000" })
class ApplicationApiTests {

	@Value("${local.server.port}")
	int port;

	@Autowired
	JdbcClient jdbc;

	@Autowired
	ApplicationService applications;

	@Autowired
	JsonMapper json;

	@BeforeEach
	void clean() {
		this.jdbc.sql("DELETE FROM notification").update();
		this.jdbc.sql("DELETE FROM application").update();
		this.jdbc.sql("DELETE FROM prep_progress").update();
		this.jdbc.sql("DELETE FROM cv_version").update();
		this.jdbc.sql("DELETE FROM offer_match").update();
		this.jdbc.sql("DELETE FROM job_offer").update();
	}

	private RestClient client() {
		return RestClient.builder()
			.baseUrl("http://127.0.0.1:" + this.port)
			.defaultHeader("X-Requested-By", "acip")
			.defaultStatusHandler(HttpStatusCode::isError, (request, response) -> {
			})
			.build();
	}

	/** Une offre et un CV prêt, directement en base : ce test porte sur la décision, pas sur la génération. */
	private UUID readyCv(String status) {
		UUID offer = UUID.randomUUID();
		this.jdbc.sql("""
				INSERT INTO job_offer (id, source, url, raw_text, text_sha256, title, company, status, analysis)
				VALUES (:id, 'URL', 'https://exemple.org/offre', 'texte', :sha, 'Administrateur systèmes', 'Exemple SA',
				        'ANALYZED', '{"contractType":"ALTERNANCE"}')""")
			.param("id", offer)
			.param("sha", offer.toString())
			.update();
		UUID cv = UUID.randomUUID();
		this.jdbc.sql("""
				INSERT INTO cv_version (id, offer_id, version, status, profile_version, cv, report, ats_passed, ats_applicable)
				VALUES (:id, :offer, 1, :status, 1,
				        '{"title":"Administrateur systèmes","letter":{"body":"Lettre"}}', '{"passed":10,"applicable":10}', 10, 10)""")
			.param("id", cv)
			.param("offer", offer)
			.param("status", status)
			.update();
		return offer;
	}

	@Test
	void aReadyCvOpensAnApprovalThatExpiresWithoutAnAnswer() {
		readyCv("READY");
		readyCv("BLOCKED");
		this.applications.tick();
		List<Map<String, Object>> list = list();
		assertThat(list).as("un CV bloqué n'est jamais proposé").hasSize(1);
		Map<String, Object> app = list.get(0);
		assertThat(app.get("status")).isEqualTo("PENDING_APPROVAL");
		assertThat(app.get("approvalDeadline")).isNotNull();
		assertThat(count("SELECT count(*) FROM notification WHERE type = 'APPROVAL_REQUESTED'")).isEqualTo(1);

		this.applications.tick();
		assertThat(list()).as("idempotent").hasSize(1);

		this.jdbc.sql("UPDATE application SET approval_deadline = now() + interval '5 minutes'").update();
		this.applications.tick();
		assertThat(count("SELECT count(*) FROM notification WHERE type = 'APPROVAL_REMINDER'")).isEqualTo(1);
		this.applications.tick();
		assertThat(count("SELECT count(*) FROM notification WHERE type = 'APPROVAL_REMINDER'")).as("un seul rappel").isEqualTo(1);

		this.jdbc.sql("UPDATE application SET approval_deadline = now() - interval '1 minute'").update();
		this.applications.tick();
		assertThat(list().get(0).get("status")).as("le silence ne vaut pas autorisation").isEqualTo("EXPIRED");
		assertThat(list().get(0).get("submittedAt")).isNull();
	}

	@Test
	void approvalFreezesTheDocumentsAndAnOfferIsSubmittedOnlyOnce() {
		readyCv("READY");
		this.applications.tick();
		String id = (String) list().get(0).get("id");

		ResponseEntity<String> early = post(id, "submitted", Map.of("channel", "MANUEL"));
		assertThat(early.getStatusCode().value()).as("pas d'envoi sans approbation").isEqualTo(422);

		Map<String, Object> approved = read(post(id, "approve", Map.of("note", "ok")).getBody());
		assertThat(approved.get("status")).isEqualTo("APPROVED");
		this.jdbc.sql("UPDATE cv_version SET cv = '{\"title\":\"modifié après coup\"}'").update();
		Map<String, Object> docs = cast(read(client().get().uri("/api/v1/applications/" + id).retrieve().body(String.class)).get("sentDocuments"));
		assertThat(cast(docs.get("cv")).get("title")).as("version envoyée figée").isEqualTo("Administrateur systèmes");

		Map<String, Object> sent = read(post(id, "submitted", Map.of("channel", "MANUEL", "proof", "Accusé de réception")).getBody());
		assertThat(sent.get("status")).isEqualTo("SUBMITTED");
		assertThat(post(id, "submitted", Map.of("channel", "MANUEL")).getStatusCode().value()).as("pas de second envoi").isEqualTo(422);

		Map<String, Object> interview = read(post(id, "response", Map.of("kind", "INTERVIEW", "note", "Entretien mardi")).getBody());
		assertThat(interview.get("status")).isEqualTo("INTERVIEW");
		List<Map<String, Object>> events = this.json.readValue(client().get().uri("/api/v1/applications/" + id + "/events").retrieve().body(String.class), List.class);
		assertThat(events.stream().map(e -> (String) e.get("type")).toList())
			.containsExactly("APPROVAL_REQUESTED", "APPLICATION_APPROVED", "APPLICATION_SUBMITTED", "INTERVIEW_DETECTED");

		Map<String, Object> dashboard = read(client().get().uri("/api/v1/dashboard").retrieve().body(String.class));
		assertThat(dashboard).containsEntry("offers", 1).containsEntry("apprenticeships", 1).containsEntry("submitted", 1)
			.containsEntry("interviews", 1);
	}

	private ResponseEntity<String> post(String id, String action, Map<String, Object> body) {
		return client().post().uri("/api/v1/applications/" + id + "/" + action)
			.contentType(MediaType.APPLICATION_JSON)
			.body(body)
			.retrieve()
			.toEntity(String.class);
	}

	private List<Map<String, Object>> list() {
		return this.json.readValue(client().get().uri("/api/v1/applications").retrieve().body(String.class), List.class);
	}

	private long count(String sql) {
		return this.jdbc.sql(sql).query(Long.class).single();
	}

	@SuppressWarnings("unchecked")
	private Map<String, Object> read(String body) {
		return this.json.readValue(body, Map.class);
	}

	@SuppressWarnings("unchecked")
	private static Map<String, Object> cast(Object value) {
		return (Map<String, Object>) value;
	}
}
