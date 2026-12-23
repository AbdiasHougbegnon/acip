package dev.acip.acceptance;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import com.sun.net.httpserver.HttpServer;
import dev.acip.TestcontainersConfiguration;
import dev.acip.aitasks.application.AiTaskService;
import dev.acip.aitasks.domain.AiTask;
import dev.acip.aitasks.domain.RunMetadata;
import dev.acip.applications.ApplicationService;
import dev.acip.cv.CvRenderTests;
import dev.acip.discovery.AutopilotService;
import dev.acip.discovery.DiscoveryService;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.MethodOrderer;
import org.junit.jupiter.api.Order;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.api.TestMethodOrder;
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
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.web.client.RestClient;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Critères d'acceptation A à O, de bout en bout, dans l'ordre d'une vraie candidature : une offre arrive par le
 * connecteur La bonne alternance (serveur local au format de l'API publiée), le worker est joué par le test (ses
 * pipelines ont leurs propres tests, sur Ollama réel pour P), puis approbation, envoi, suivi et reprise.
 */
@Import(TestcontainersConfiguration.class)
@SpringBootTest(webEnvironment = WebEnvironment.RANDOM_PORT,
		properties = { "acip.lba.token=cle-de-test", "acip.cv.advance-interval-ms=3600000", "acip.autopilot.enabled=true",
				"acip.autopilot.initial-delay-ms=3600000",
				"acip.internal.token=jeton-de-test" })
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
class AcceptanceTests {

	static final HttpServer LBA;

	static {
		try {
			LBA = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
		}
		catch (IOException ex) {
			throw new IllegalStateException(ex);
		}
		LBA.createContext("/api/job/v1/search", exchange -> {
			boolean authorized = "Bearer cle-de-test".equals(exchange.getRequestHeaders().getFirst("Authorization"));
			byte[] body = (authorized ? dev.acip.discovery.LbaClientTests.RESPONSE : "{}").getBytes(StandardCharsets.UTF_8);
			exchange.getResponseHeaders().add("Content-Type", "application/json");
			exchange.sendResponseHeaders(authorized ? 200 : 401, body.length);
			exchange.getResponseBody().write(body);
			exchange.close();
		});
		LBA.start();
	}

	@DynamicPropertySource
	static void lba(DynamicPropertyRegistry registry) {
		registry.add("acip.lba.base-url", () -> "http://127.0.0.1:" + LBA.getAddress().getPort() + "/api");
	}

	@AfterAll
	void stop() {
		LBA.stop(0);
	}

	@Value("${local.server.port}")
	int port;

	@Autowired
	JdbcClient jdbc;

	@Autowired
	JsonMapper json;

	@Autowired
	AiTaskService tasks;

	@Autowired
	DiscoveryService discovery;

	@Autowired
	AutopilotService autopilot;

	@Autowired
	ApplicationService applications;

	UUID offerId;

	String cvId;

	String applicationId;

	@Test
	@Order(1)
	void acceptanceA_DetectedStoredAndLinkedToItsSource() {
		for (String table : List.of("notification", "application", "prep_progress", "cv_version", "offer_match",
				"discovered_offer", "discovery_run", "job_offer", "profile")) {
			this.jdbc.sql("DELETE FROM " + table).update();
		}
		client().put().uri("/api/v1/profile").contentType(MediaType.APPLICATION_JSON)
			.body(Map.of("data", Map.of("identity", Map.of("firstName", "Alex", "lastName", "Démo", "email", "alex@example.org",
					"phone", "0600000000"), "skills", List.of(Map.of("name", "Linux"))), "version", 0))
			.retrieve().toBodilessEntity();
		this.discovery.scheduled();
		Map<String, Object> link = this.jdbc.sql("""
				SELECT d.offer_id, s.kind, o.source, o.url FROM discovered_offer d
				JOIN discovery_source s ON s.id = d.source_id JOIN job_offer o ON o.id = d.offer_id""").query().singleRow();
		assertThat(link).containsEntry("kind", "LBA").containsEntry("source", "CONNECTOR");
		assertThat((String) link.get("url")).startsWith("https://labonnealternance");
		this.offerId = (UUID) link.get("offer_id");
		this.discovery.scheduled();
		assertThat(this.jdbc.sql("SELECT count(*) FROM job_offer").query(Long.class).single()).as("pas de doublon").isEqualTo(1);
	}

	@Test
	@Order(2)
	void acceptanceB_C_ClassifiedAndAnalysed() {
		AiTask analysis = this.tasks.lease("w", List.of("offer.analyze")).orElseThrow();
		assertThat((String) this.tasks.readJson(analysis.payloadJson()).get("text")).contains("Administrateur systèmes");
		this.tasks.complete(analysis.id(), analysis.leaseToken(), Map.of("analysis", Map.of("title", "Administrateur systèmes et réseaux",
				"company", "EXEMPLE SA", "contractType", "ALTERNANCE", "missions", List.of("Administrer le parc Windows et Linux"),
				"requirements", List.of(Map.of("text", "Linux", "category", "TECHNIQUE", "mandatory", true, "importance", 3),
						Map.of("text", "Active Directory", "category", "TECHNIQUE", "mandatory", true, "importance", 2)),
				"keywords", List.of(Map.of("term", "Linux", "weight", 9, "mandatory", true)))),
				new RunMetadata("qwen3.5:4b", null, "offer-analyze.v1", null, 1000L, null, null));
		Map<String, Object> detail = read(client().get().uri("/api/v1/offers/" + this.offerId).retrieve().body(String.class));
		assertThat(cast(detail.get("offer")).get("status")).isEqualTo("ANALYZED");
		assertThat(read(client().get().uri("/api/v1/dashboard").retrieve().body(String.class))).containsEntry("apprenticeships", 1);
		assertThat((List<?>) cast(detail.get("analysis")).get("requirements")).hasSize(2);
	}

	@Test
	@Order(3)
	void acceptanceD_MatchedAndJustified() {
		AiTask match = this.tasks.lease("w", List.of("match.compute")).orElseThrow();
		this.tasks.complete(match.id(), match.leaseToken(), Map.of("scores", Map.of("fit", 72), "priority", "HAUTE",
				"matrix", List.of(Map.of("requirement", "Linux", "category", "TECHNIQUE", "mandatory", true, "importance", 3,
						"level", "EXACT", "evidence", List.of(Map.of("text", "Linux"))),
						Map.of("requirement", "Active Directory", "category", "TECHNIQUE", "mandatory", true, "importance", 2,
								"level", "ABSENT", "evidence", List.of()))),
				new RunMetadata("embeddinggemma", null, "match.v1", null, 100L, null, null));
		client().get().uri("/api/v1/offers/" + this.offerId).retrieve().toBodilessEntity();
		Map<String, Object> m = this.jdbc.sql("SELECT fit, priority, result::text AS r FROM offer_match WHERE offer_id = :id")
			.param("id", this.offerId).query().singleRow();
		assertThat(m).containsEntry("fit", 72).containsEntry("priority", "HAUTE");
		assertThat((String) m.get("r")).contains("evidence");
	}

	@Test
	@Order(4)
	void acceptanceE_F_ExpertAgentStartsAutomaticallyAndProducesCvAndLetter() {
		this.jdbc.sql("UPDATE auto_rule SET all_companies = true WHERE is_default").update();
		this.autopilot.tick();
		this.cvId = this.jdbc.sql("SELECT id::text FROM cv_version WHERE offer_id = :id").param("id", this.offerId)
			.query(String.class).single();
		AiTask generation = this.tasks.lease("w", List.of("cv.generate")).orElseThrow();
		assertThat(this.tasks.readJson(generation.payloadJson())).containsKeys("profile", "analysis", "match");
		Map<String, Object> cv = new java.util.HashMap<>(this.json.readValue(CvRenderTests.CV, Map.class));
		cv.put("letter", this.json.readValue(CvRenderTests.LETTER, Map.class));
		this.tasks.complete(generation.id(), generation.leaseToken(), Map.of("cv", cv, "plan", Map.of("headline", "Administrateur")),
				new RunMetadata("qwen3.5:4b", null, "cv-generate.v4", null, 1000L, null, null));
		client().get().uri("/api/v1/cv/" + this.cvId).retrieve().toBodilessEntity();
		assertThat(client().get().uri("/api/v1/cv/" + this.cvId + "/docx").retrieve().toEntity(byte[].class).getStatusCode().value()).isEqualTo(200);
		ResponseEntity<byte[]> letter = client().get().uri("/api/v1/cv/" + this.cvId + "/letter/pdf").retrieve().toEntity(byte[].class);
		assertThat(new String(letter.getBody(), 0, 5)).isEqualTo("%PDF-");
	}

	@Test
	@Order(5)
	void acceptanceG_H_TestedIndependentlyOnRenderedFilesAndTraced() {
		AiTask evaluation = this.tasks.lease("w", List.of("ats.evaluate")).orElseThrow();
		Map<String, Object> rendered = cast(this.tasks.readJson(evaluation.payloadJson()).get("rendered"));
		assertThat((String) rendered.get("pdfText")).contains("Alex Démo");
		this.tasks.complete(evaluation.id(), evaluation.leaseToken(),
				Map.of("report", Map.of("passed", 10, "applicable", 10, "score", 91, "tests", List.of(), "correctable", List.of())),
				new RunMetadata("embeddinggemma", null, "ats.v1", null, 100L, null, null));
		Map<String, Object> v = read(client().get().uri("/api/v1/cv/" + this.cvId).retrieve().body(String.class));
		assertThat(v).containsEntry("status", "READY").containsEntry("atsPassed", 10);
		assertThat(client().get().uri("/api/v1/cv/" + this.cvId + "/report/pdf").retrieve().toEntity(byte[].class).getStatusCode().value())
			.isEqualTo(200);
		assertThat(this.jdbc.sql("SELECT count(*) FROM cv_cycle WHERE cv_version_id = CAST(:id AS uuid)").param("id", this.cvId)
			.query(Long.class).single()).isEqualTo(1);
		assertThat(this.jdbc.sql("SELECT count(*) FROM agent_run r JOIN ai_task t ON t.id = r.task_id WHERE t.type IN ('cv.generate', 'ats.evaluate')")
			.query(Long.class).single()).isGreaterThanOrEqualTo(2);
	}

	@Test
	@Order(6)
	void acceptanceI_J_NotifiedAndNothingLeavesWithoutApproval() {
		this.applications.tick();
		Map<String, Object> app = list().get(0);
		this.applicationId = (String) app.get("id");
		assertThat(app.get("status")).isEqualTo("PENDING_APPROVAL");
		assertThat(this.jdbc.sql("SELECT count(*) FROM notification WHERE type = 'APPROVAL_REQUESTED'").query(Long.class).single()).isEqualTo(1);
		assertThat(post("submitted", Map.of()).getStatusCode().value()).isEqualTo(422);
		assertThat(this.tasks.lease("w", List.of("application.submit"))).as("aucune soumission avant approbation").isEmpty();
	}

	@Test
	@Order(7)
	void acceptanceK_SubmittedOnlyOnceAfterApproval() {
		assertThat(read(post("approve", Map.of()).getBody())).containsEntry("submissionState", "QUEUED");
		AiTask submit = this.tasks.lease("w", List.of("application.submit")).orElseThrow();
		this.tasks.complete(submit.id(), submit.leaseToken(), Map.of("status", "SUBMITTED", "confirmation", "Merci pour votre candidature"),
				new RunMetadata("chrome", null, "submit.v1", null, 1000L, null, null));
		this.applications.tick();
		assertThat(read(client().get().uri("/api/v1/applications/" + this.applicationId).retrieve().body(String.class)))
			.containsEntry("status", "SUBMITTED");
		assertThat(post("submitted", Map.of()).getStatusCode().value()).isEqualTo(422);
		assertThat(post("submit", Map.of()).getStatusCode().value()).isEqualTo(422);
	}

	@Test
	@Order(8)
	void acceptanceL_M_FollowedUpAndInterviewUsesTheSentDocuments() {
		this.jdbc.sql("UPDATE cv_version SET cv = '{\"title\":\"modifié après envoi\"}' WHERE id = CAST(:id AS uuid)").param("id", this.cvId).update();
		Map<String, Object> interview = read(post("response", Map.of("kind", "INTERVIEW", "note", "Entretien jeudi")).getBody());
		assertThat(interview.get("status")).isEqualTo("INTERVIEW");
		assertThat(cast(cast(interview.get("sentDocuments")).get("cv")).get("title"))
			.isEqualTo("Administrateur systèmes et réseaux en alternance");
		Map<String, Object> prep = read(client().get().uri("/api/v1/offers/" + this.offerId + "/prerequisites").retrieve().body(String.class));
		assertThat((List<?>) prep.get("items")).isNotEmpty();
	}

	@Test
	@Order(9)
	void acceptanceN_O_ResearchRunsAloneAndAnInterruptedTaskIsResumed() {
		long runs = this.jdbc.sql("SELECT count(*) FROM discovery_run").query(Long.class).single();
		this.discovery.scheduled();
		assertThat(this.jdbc.sql("SELECT count(*) FROM discovery_run").query(Long.class).single()).isGreaterThan(runs);

		var queued = this.tasks.enqueue("acceptance.resume", Map.of("x", 1), 0, "acceptance-" + UUID.randomUUID()).task();
		AiTask leased = this.tasks.lease("worker-arrete", List.of("acceptance.resume")).orElseThrow();
		this.jdbc.sql("UPDATE ai_task SET lease_expires_at = now() - interval '1 second' WHERE id = :id").param("id", leased.id()).update();
		this.tasks.reapExpiredLeases();
		AiTask again = this.tasks.lease("worker-redemarre", List.of("acceptance.resume")).orElseThrow();
		assertThat(again.id()).as("la tâche interrompue est reprise").isEqualTo(queued.id());
		assertThat(this.jdbc.sql("SELECT count(*) FROM agent_run WHERE task_id = :id").param("id", queued.id()).query(Long.class).single())
			.as("l'interruption est tracée").isEqualTo(1);
		this.jdbc.sql("DELETE FROM agent_run WHERE task_id = :id").param("id", queued.id()).update();
		this.jdbc.sql("DELETE FROM ai_task WHERE type = 'acceptance.resume'").update();
	}

	private RestClient client() {
		return RestClient.builder()
			.baseUrl("http://127.0.0.1:" + this.port)
			.defaultHeader("X-Requested-By", "acip")
			.defaultStatusHandler(HttpStatusCode::isError, (request, response) -> {
			})
			.build();
	}

	private ResponseEntity<String> post(String action, Map<String, Object> body) {
		return client().post().uri("/api/v1/applications/" + this.applicationId + "/" + action)
			.contentType(MediaType.APPLICATION_JSON).body(body).retrieve().toEntity(String.class);
	}

	private List<Map<String, Object>> list() {
		return this.json.readValue(client().get().uri("/api/v1/applications").retrieve().body(String.class), List.class);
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
