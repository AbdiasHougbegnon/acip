package dev.acip.cv;

import java.util.List;
import java.util.Map;

import dev.acip.TestcontainersConfiguration;
import dev.acip.aitasks.application.AiTaskService;
import dev.acip.aitasks.domain.AiTask;
import dev.acip.aitasks.domain.RunMetadata;
import dev.acip.offers.OfferApiTests;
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

/** Génération d'un CV : préconditions, version, contrôle bloquant, rendu PDF et DOCX. */
@Import(TestcontainersConfiguration.class)
@SpringBootTest(webEnvironment = WebEnvironment.RANDOM_PORT)
class CvApiTests {

	@Value("${local.server.port}")
	int port;

	@Autowired
	JsonMapper json;

	@Autowired
	AiTaskService tasks;

	@Autowired
	JdbcClient jdbc;

	@BeforeEach
	void clean() {
		this.jdbc.sql("DELETE FROM cv_version").update();
		this.jdbc.sql("DELETE FROM offer_match").update();
		this.jdbc.sql("DELETE FROM job_offer").update();
		this.jdbc.sql("DELETE FROM profile").update();
		this.jdbc.sql("""
				DELETE FROM agent_run WHERE task_id IN
				(SELECT id FROM ai_task WHERE type IN ('offer.analyze', 'match.compute', 'cv.generate'))""").update();
		this.jdbc.sql("DELETE FROM ai_task WHERE type IN ('offer.analyze', 'match.compute', 'cv.generate')").update();
	}

	private RestClient client() {
		return RestClient.builder()
			.baseUrl("http://127.0.0.1:" + this.port)
			.defaultHeader("X-Requested-By", "acip")
			.defaultStatusHandler(HttpStatusCode::isError, (request, response) -> {
			})
			.build();
	}

	@Test
	void cvIsGeneratedVersionedAndRendered() {
		String offerId = readyOffer();
		ResponseEntity<String> created = client().post().uri("/api/v1/offers/" + offerId + "/cv").retrieve().toEntity(String.class);
		assertThat(created.getStatusCode().value()).as(created.getBody()).isEqualTo(201);
		Map<String, Object> v1 = read(created.getBody());
		assertThat(v1.get("version")).isEqualTo(1);
		assertThat(v1.get("status")).isEqualTo("GENERATING");

		AiTask task = this.tasks.lease("w", List.of("cv.generate")).orElseThrow();
		assertThat(this.tasks.readJson(task.payloadJson())).containsKeys("profile", "analysis", "match");
		Map<String, Object> cv = this.json.readValue(CvRenderTests.CV, Map.class);
		this.tasks.complete(task.id(), task.leaseToken(), Map.of("cv", cv, "plan", Map.of("headline", "x")),
				new RunMetadata("qwen3.5", null, "cv-generate.v1", null, 1000L, null, null));

		Map<String, Object> ready = read(client().get().uri("/api/v1/cv/" + v1.get("id")).retrieve().body(String.class));
		assertThat(ready.get("status")).isEqualTo("READY");
		assertThat(this.tasks.get(task.id()).payloadJson()).as("copie du profil effacée").isEqualTo("{}");

		ResponseEntity<byte[]> pdf = client().get().uri("/api/v1/cv/" + v1.get("id") + "/pdf?photo=false").retrieve()
			.toEntity(byte[].class);
		assertThat(pdf.getHeaders().getContentType()).isEqualTo(MediaType.APPLICATION_PDF);
		assertThat(new String(pdf.getBody(), 0, 5)).isEqualTo("%PDF-");
		assertThat(pdf.getHeaders().getContentDisposition().getFilename()).isEqualTo("CV_Alex_Demo_Exemple-SA_v1_sans-photo.pdf");
		ResponseEntity<byte[]> docx = client().get().uri("/api/v1/cv/" + v1.get("id") + "/docx").retrieve().toEntity(byte[].class);
		assertThat(docx.getStatusCode().value()).isEqualTo(200);
		assertThat(docx.getBody()[0]).isEqualTo((byte) 'P');

		Map<String, Object> v2 = read(client().post().uri("/api/v1/offers/" + offerId + "/cv").retrieve().body(String.class));
		assertThat(v2.get("version")).isEqualTo(2);
	}

	@Test
	void aBlockingFactCheckMarksTheVersionBlocked() {
		String offerId = readyOffer();
		String id = (String) read(client().post().uri("/api/v1/offers/" + offerId + "/cv").retrieve().body(String.class)).get("id");
		AiTask task = this.tasks.lease("w", List.of("cv.generate")).orElseThrow();
		Map<String, Object> cv = Map.of("header", Map.of("firstName", "Alex"), "checks",
				List.of(Map.of("level", "BLOQUANT", "where", "Accroche", "message", "Bac+8 absent du profil")));
		this.tasks.complete(task.id(), task.leaseToken(), Map.of("cv", cv, "plan", Map.of()),
				new RunMetadata("qwen3.5", null, "cv-generate.v1", null, 1000L, null, null));
		assertThat(read(client().get().uri("/api/v1/cv/" + id).retrieve().body(String.class)).get("status")).isEqualTo("BLOCKED");
	}

	@Test
	void generationNeedsAProfileAndAFinishedMatch() {
		String body = client().post().uri("/api/v1/offers")
			.contentType(MediaType.APPLICATION_JSON)
			.body(Map.of("text", OfferApiTests.OFFER))
			.retrieve()
			.body(String.class);
		String offerId = (String) read(body).get("id");
		ResponseEntity<String> refused = client().post().uri("/api/v1/offers/" + offerId + "/cv").retrieve().toEntity(String.class);
		assertThat(refused.getStatusCode().value()).isEqualTo(422);
		assertThat(refused.getBody()).contains("pas encore analysée");
	}

	/** Profil enregistré, offre analysée, comparaison terminée : prêt pour un CV. */
	private String readyOffer() {
		client().put().uri("/api/v1/profile").contentType(MediaType.APPLICATION_JSON)
			.body(Map.of("data", Map.of("identity", Map.of("firstName", "Alex", "lastName", "Démo"), "skills",
					List.of(Map.of("name", "Java"))), "version", 0))
			.retrieve().toBodilessEntity();
		String offerId = (String) read(client().post().uri("/api/v1/offers").contentType(MediaType.APPLICATION_JSON)
			.body(Map.of("text", OfferApiTests.OFFER)).retrieve().body(String.class)).get("id");
		AiTask analysis = this.tasks.lease("w", List.of("offer.analyze")).orElseThrow();
		this.tasks.complete(analysis.id(), analysis.leaseToken(),
				Map.of("analysis", Map.of("title", "Développeur Java", "company", "Exemple SA", "contractType", "ALTERNANCE")),
				new RunMetadata("qwen3.5", null, "offer-analyze.v1", null, 1000L, null, null));
		client().get().uri("/api/v1/offers/" + offerId).retrieve().toBodilessEntity();
		AiTask match = this.tasks.lease("w", List.of("match.compute")).orElseThrow();
		this.tasks.complete(match.id(), match.leaseToken(), Map.of("scores", Map.of("fit", 60), "priority", "MOYENNE"),
				new RunMetadata("embeddinggemma", null, "match.v1", null, 100L, null, null));
		client().get().uri("/api/v1/offers/" + offerId).retrieve().toBodilessEntity();
		return offerId;
	}

	@SuppressWarnings("unchecked")
	private Map<String, Object> read(String body) {
		return this.json.readValue(body, Map.class);
	}
}
