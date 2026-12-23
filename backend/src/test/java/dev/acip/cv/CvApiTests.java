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

/** Génération d'un CV : préconditions, version, aucun blocage, rendu PDF et DOCX. */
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
		this.jdbc.sql("DELETE FROM prep_progress").update();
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

		Map<String, Object> evaluating = read(client().get().uri("/api/v1/cv/" + v1.get("id")).retrieve().body(String.class));
		assertThat(evaluating.get("status")).isEqualTo("EVALUATING");
		assertThat(this.tasks.get(task.id()).payloadJson()).as("copie du profil effacée").isEqualTo("{}");
		AiTask evaluation = this.tasks.lease("w", List.of("ats.evaluate")).orElseThrow();
		Map<String, Object> rendered = cast(this.tasks.readJson(evaluation.payloadJson()).get("rendered"));
		assertThat((String) rendered.get("pdfText")).as("les tests portent sur le PDF réellement rendu").contains("Alex Démo");
		assertThat(rendered.get("pdfPages")).isEqualTo(1);
		this.tasks.complete(evaluation.id(), evaluation.leaseToken(), Map.of("report", report(9, 9, List.of())),
				new RunMetadata("embeddinggemma", null, "ats.v1", null, 100L, null, null));
		Map<String, Object> ready = read(client().get().uri("/api/v1/cv/" + v1.get("id")).retrieve().body(String.class));
		assertThat(ready.get("status")).isEqualTo("READY");
		assertThat(ready.get("atsPassed")).isEqualTo(9);
		assertThat(ready.get("bestCycle")).isEqualTo(0);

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
	void nothingBlocksAFinishedCv() {
		String offerId = readyOffer();
		String id = (String) read(client().post().uri("/api/v1/offers/" + offerId + "/cv").retrieve().body(String.class)).get("id");
		AiTask task = this.tasks.lease("w", List.of("cv.generate")).orElseThrow();
		Map<String, Object> cv = Map.of("header", Map.of("firstName", "Alex"), "title", "Titre", "checks",
				List.of(Map.of("level", "BLOQUANT", "where", "Accroche", "message", "Bac+8 absent du profil")));
		this.tasks.complete(task.id(), task.leaseToken(), Map.of("cv", cv, "plan", Map.of()),
				new RunMetadata("qwen3.5", null, "cv-generate.v1", null, 1000L, null, null));
		client().get().uri("/api/v1/cv/" + id).retrieve().toBodilessEntity();
		AiTask evaluation = this.tasks.lease("w", List.of("ats.evaluate")).orElseThrow();
		this.tasks.complete(evaluation.id(), evaluation.leaseToken(), Map.of("report", report(9, 9, List.of())),
				new RunMetadata("embeddinggemma", null, "ats.v1", null, 100L, null, null));
		assertThat(read(client().get().uri("/api/v1/cv/" + id).retrieve().body(String.class)).get("status")).isEqualTo("READY");
	}

	@Test
	void correctableFailuresTriggerAnOptimisationCycleAndTheBestCycleIsKept() {
		String offerId = readyOffer();
		String id = (String) read(client().post().uri("/api/v1/offers/" + offerId + "/cv").retrieve().body(String.class)).get("id");
		AiTask generation = this.tasks.lease("w", List.of("cv.generate")).orElseThrow();
		Map<String, Object> cv0 = this.json.readValue(CvRenderTests.CV, Map.class);
		this.tasks.complete(generation.id(), generation.leaseToken(), Map.of("cv", cv0, "plan", Map.of("headline", "x")),
				new RunMetadata("qwen3.5:4b", null, "cv-generate.v3", null, 1000L, null, null));
		advance(id);

		AiTask eval0 = this.tasks.lease("w", List.of("ats.evaluate")).orElseThrow();
		List<Map<String, Object>> failures = List.of(Map.of("reason", "Mots-clés absents", "correctable", true, "hint", "x",
				"terms", List.of("Kubernetes")));
		this.tasks.complete(eval0.id(), eval0.leaseToken(), Map.of("report", report(7, 9, failures)),
				new RunMetadata("embeddinggemma", null, "ats.v1", null, 100L, null, null));
		assertThat(advance(id).get("status")).isEqualTo("OPTIMIZING");

		AiTask optimize = this.tasks.lease("w", List.of("cv.optimize")).orElseThrow();
		Map<String, Object> optPayload = this.tasks.readJson(optimize.payloadJson());
		assertThat(optPayload).containsKeys("profile", "cv", "report", "plan");
		Map<String, Object> cv1 = new java.util.HashMap<>(cv0);
		cv1.put("title", "Administrateur systèmes et réseaux, Kubernetes");
		this.tasks.complete(optimize.id(), optimize.leaseToken(), Map.of("cv", cv1),
				new RunMetadata("qwen3.5:4b", null, "cv-optimize.v1", null, 1000L, null, null));
		Map<String, Object> cycle1 = advance(id);
		assertThat(cycle1.get("status")).isEqualTo("EVALUATING");
		assertThat(cycle1.get("cycle")).isEqualTo(1);
		assertThat(this.tasks.get(optimize.id()).payloadJson()).as("copie du profil effacée").isEqualTo("{}");

		AiTask eval1 = this.tasks.lease("w", List.of("ats.evaluate")).orElseThrow();
		this.tasks.complete(eval1.id(), eval1.leaseToken(), Map.of("report", report(9, 9, List.of())),
				new RunMetadata("embeddinggemma", null, "ats.v1", null, 100L, null, null));
		Map<String, Object> done = advance(id);
		assertThat(done.get("status")).isEqualTo("READY");
		assertThat(done.get("bestCycle")).isEqualTo(1);
		assertThat(cast(done.get("cv")).get("title")).isEqualTo("Administrateur systèmes et réseaux, Kubernetes");
		List<?> cycles = this.json.readValue(client().get().uri("/api/v1/cv/" + id + "/cycles").retrieve().body(String.class), List.class);
		assertThat(cycles).hasSize(2);
		ResponseEntity<byte[]> report = client().get().uri("/api/v1/cv/" + id + "/report/pdf").retrieve().toEntity(byte[].class);
		assertThat(report.getStatusCode().value()).isEqualTo(200);
		assertThat(report.getHeaders().getContentDisposition().getFilename()).startsWith("Rapport-ATS_Alex_Demo");
	}

	@Test
	void aFaultyCycleNeverWinsEvenWithABetterScore() {
		String offerId = readyOffer();
		String id = (String) read(client().post().uri("/api/v1/offers/" + offerId + "/cv").retrieve().body(String.class)).get("id");
		RunMetadata run = new RunMetadata("m", null, "v", null, 100L, null, null);
		AiTask generation = this.tasks.lease("w", List.of("cv.generate")).orElseThrow();
		Map<String, Object> clean = this.json.readValue(CvRenderTests.CV, Map.class);
		Map<String, Object> faulty = new java.util.HashMap<>(clean);
		faulty.put("experiences", List.of(Map.of("company", "Démo SAS", "title", "Stagiaire", "bullets",
				List.of("Tests de l'assistant chez Exemple SA"))));
		this.tasks.complete(generation.id(), generation.leaseToken(), Map.of("cv", faulty, "plan", Map.of()), run);
		advance(id);
		List<Map<String, Object>> failures = List.of(Map.of("reason", "x", "correctable", true, "hint", "x", "terms", List.of("y")));
		AiTask eval0 = this.tasks.lease("w", List.of("ats.evaluate")).orElseThrow();
		this.tasks.complete(eval0.id(), eval0.leaseToken(), Map.of("report", report(8, 9, failures)), run);
		advance(id);
		AiTask optimize = this.tasks.lease("w", List.of("cv.optimize")).orElseThrow();
		this.tasks.complete(optimize.id(), optimize.leaseToken(), Map.of("cv", clean), run);
		advance(id);
		AiTask eval1 = this.tasks.lease("w", List.of("ats.evaluate")).orElseThrow();
		this.tasks.complete(eval1.id(), eval1.leaseToken(), Map.of("report", report(7, 9, failures)), run);
		Map<String, Object> done = advance(id);
		assertThat(done.get("status")).isEqualTo("READY");
		assertThat(done.get("bestCycle")).isEqualTo(1);
	}

	private Map<String, Object> advance(String id) {
		return read(client().get().uri("/api/v1/cv/" + id).retrieve().body(String.class));
	}

	private static Map<String, Object> report(int passed, int applicable, List<Map<String, Object>> correctable) {
		return Map.of("passed", passed, "applicable", applicable, "score", 70 + passed, "tests", List.of(),
				"correctable", correctable);
	}

	@SuppressWarnings("unchecked")
	private static Map<String, Object> cast(Object value) {
		return (Map<String, Object>) value;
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

	@Test
	void prerequisitesPutWhatTheCvClaimsFirstAndKeepTheRevisionProgress() {
		String offerId = readyOffer();
		String id = (String) read(client().post().uri("/api/v1/offers/" + offerId + "/cv").retrieve().body(String.class)).get("id");
		AiTask generation = this.tasks.lease("w", List.of("cv.generate")).orElseThrow();
		Map<String, Object> cv = new java.util.HashMap<>(this.json.readValue(CvRenderTests.CV, Map.class));
		cv.put("added", List.of(Map.of("kind", "COMPETENCE", "text", "Kubernetes", "where", "Compétences")));
		this.tasks.complete(generation.id(), generation.leaseToken(), Map.of("cv", cv, "plan", Map.of()),
				new RunMetadata("qwen3.5:4b", null, "cv-generate.v4", null, 1000L, null, null));
		advance(id);
		AiTask evaluation = this.tasks.lease("w", List.of("ats.evaluate")).orElseThrow();
		this.tasks.complete(evaluation.id(), evaluation.leaseToken(), Map.of("report", report(10, 10, List.of())),
				new RunMetadata("embeddinggemma", null, "ats.v1", null, 100L, null, null));
		assertThat(advance(id).get("status")).isEqualTo("READY");

		Map<String, Object> prep = read(client().get().uri("/api/v1/offers/" + offerId + "/prerequisites").retrieve().body(String.class));
		List<Map<String, Object>> items = (List<Map<String, Object>>) prep.get("items");
		assertThat(items).isNotEmpty();
		assertThat(items.get(0)).containsEntry("name", "Kubernetes").containsEntry("group", "IMPERATIF")
			.containsEntry("priority", "Élevée");
		assertThat((String) items.get(0).get("candidateLevel")).contains("pas encore prouvé");
		assertThat(prep.get("progress")).isEqualTo(0);

		Map<String, Object> marked = read(client().put().uri("/api/v1/offers/" + offerId + "/prerequisites")
			.contentType(MediaType.APPLICATION_JSON)
			.body(Map.of("key", items.get(0).get("key"), "done", true))
			.retrieve()
			.body(String.class));
		assertThat(marked.get("done")).isEqualTo(1);
		assertThat((Integer) marked.get("progress")).isPositive();
	}

	@Autowired
	dev.acip.applications.ApplicationService applications;

	@Test
	void aLabVersionUsesTheSyntheticProfileAndIsNeverProposedForSending() {
		String offerId = readyOffer();
		String id = (String) read(client().post().uri("/api/v1/offers/" + offerId + "/cv?lab=true").retrieve().body(String.class)).get("id");
		AiTask generation = this.tasks.lease("w", List.of("cv.generate")).orElseThrow();
		Map<String, Object> payload = this.tasks.readJson(generation.payloadJson());
		assertThat(payload).containsEntry("lab", true).doesNotContainKey("profile");
		Map<String, Object> cv = new java.util.HashMap<>(this.json.readValue(CvRenderTests.CV, Map.class));
		cv.put("lab", true);
		Map<String, Object> synthetic = Map.of("synthetic", true, "identity", Map.of("lastName", "Fictif"));
		this.tasks.complete(generation.id(), generation.leaseToken(),
				Map.of("cv", cv, "plan", Map.of(), "syntheticProfile", synthetic),
				new RunMetadata("qwen3.5:4b", null, "cv-generate.v4", null, 1000L, null, null));
		advance(id);
		AiTask eval0 = this.tasks.lease("w", List.of("ats.evaluate")).orElseThrow();
		this.tasks.complete(eval0.id(), eval0.leaseToken(), Map.of("report", report(8, 10, List.of(Map.of("reason", "x",
				"correctable", true, "hint", "x", "terms", List.of())))),
				new RunMetadata("embeddinggemma", null, "ats.v1", null, 100L, null, null));
		advance(id);
		AiTask optimize = this.tasks.lease("w", List.of("cv.optimize")).orElseThrow();
		assertThat(cast(this.tasks.readJson(optimize.payloadJson()).get("profile"))).as("profil fictif, pas le réel")
			.containsEntry("synthetic", true);
		this.tasks.fail(optimize.id(), optimize.leaseToken(), "arrêt du test", false,
				new RunMetadata("qwen3.5:4b", null, "cv-optimize.v4", null, 1000L, null, null));
		Map<String, Object> done = advance(id);
		assertThat(done.get("status")).isEqualTo("READY");
		assertThat(done.get("lab")).isEqualTo(true);
		this.applications.tick();
		assertThat(this.applications.list(null)).as("une simulation n'est jamais proposée à l'envoi").isEmpty();
		ResponseEntity<byte[]> pdf = client().get().uri("/api/v1/cv/" + id + "/pdf?photo=false").retrieve().toEntity(byte[].class);
		assertThat(pdf.getHeaders().getContentDisposition().getFilename()).startsWith("SIMULATION_CV_");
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
