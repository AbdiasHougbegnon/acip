package dev.acip.offers;

import java.util.List;
import java.util.Map;
import java.util.UUID;

import dev.acip.TestcontainersConfiguration;
import dev.acip.aitasks.application.AiTaskService;
import dev.acip.aitasks.domain.AiTask;
import dev.acip.aitasks.domain.AiTaskStatus;
import dev.acip.aitasks.domain.RunMetadata;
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

/** Parcours HTTP des offres : import, analyse par le worker, doublon, refus, nouvelle analyse, suppression. */
@Import(TestcontainersConfiguration.class)
@SpringBootTest(webEnvironment = WebEnvironment.RANDOM_PORT)
public class OfferApiTests {

	public static final String OFFER = """
			Alternance — Développeur Java (H/F) chez Exemple SA, Nanterre (92).
			Rythme : 3 semaines en entreprise, 1 semaine à l'école. Début : septembre 2027.
			Missions : développer des API REST en Java et Spring Boot, écrire des tests automatisés.
			Profil : Bac+3 minimum, préparation d'un Bac+5 en informatique, anglais B2.""";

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
		this.jdbc.sql("DELETE FROM job_offer").update();
		this.jdbc.sql("DELETE FROM agent_run WHERE task_id IN (SELECT id FROM ai_task WHERE type = 'offer.analyze')")
			.update();
		this.jdbc.sql("DELETE FROM ai_task WHERE type = 'offer.analyze'").update();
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
	void pastedOfferIsAnalysedByTheWorkerAndDuplicatesAreNotReimported() {
		ResponseEntity<String> created = post(Map.of("text", OFFER));
		assertThat(created.getStatusCode().value()).isEqualTo(201);
		String id = (String) read(created.getBody()).get("id");
		assertThat(read(created.getBody()).get("status")).isEqualTo("ANALYZING");
		assertThat(read(created.getBody()).get("title")).as("première ligne de l'annonce, en attendant l'analyse")
			.isEqualTo(OFFER.strip().lines().findFirst().orElseThrow());

		AiTask leased = this.tasks.lease("w", List.of("offer.analyze")).orElseThrow();
		assertThat((String) this.tasks.readJson(leased.payloadJson()).get("text")).contains("Exemple SA");
		Map<String, Object> analysis = Map.of("title", "Développeur Java en alternance", "company", "Exemple SA",
				"location", "Nanterre", "contractType", "ALTERNANCE", "startDate", "2027-09", "missions",
				List.of("Développer des API REST"), "requirements",
				List.of(Map.of("text", "Java", "category", "TECHNIQUE", "mandatory", true, "importance", 3)),
				"keywords", List.of(Map.of("term", "Java", "weight", 10, "mandatory", true)), "employerTerms",
				List.of("Programme Orion"));
		this.tasks.complete(leased.id(), leased.leaseToken(), Map.of("analysis", analysis),
				new RunMetadata("qwen3.5", null, "offer-analyze.v1", null, 1000L, null, null));

		Map<String, Object> detail = read(client().get().uri("/api/v1/offers/" + id).retrieve().body(String.class));
		Map<String, Object> offer = cast(detail.get("offer"));
		assertThat(offer.get("status")).isEqualTo("ANALYZED");
		assertThat(offer.get("company")).isEqualTo("Exemple SA");
		assertThat(cast(detail.get("analysis")).get("contractType")).isEqualTo("ALTERNANCE");
		assertThat(cast(detail.get("analysis")).get("employerTerms")).as("gardé pour les tests ATS")
			.isEqualTo(List.of("Programme Orion"));

		ResponseEntity<String> again = post(Map.of("text", "  " + OFFER + "\n\n"));
		assertThat(again.getStatusCode().value()).as("même texte : pas de doublon").isEqualTo(200);
		assertThat(read(again.getBody()).get("id")).isEqualTo(id);
	}

	@Test
	void invalidOffersAreRefusedWithAMessage() {
		ResponseEntity<String> tooShort = post(Map.of("text", "Alternance Java."));
		assertThat(tooShort.getStatusCode().value()).isEqualTo(422);
		assertThat(tooShort.getBody()).contains("trop court");

		ResponseEntity<String> linkedin = post(Map.of("url", "https://www.linkedin.com/jobs/view/1"));
		assertThat(linkedin.getStatusCode().value()).isEqualTo(422);
		assertThat(linkedin.getBody()).contains("linkedin.com");

		ResponseEntity<String> local = post(Map.of("url", "http://127.0.0.1:8080/actuator/health"));
		assertThat(local.getStatusCode().value()).as("une URL ne peut pas viser la machine").isEqualTo(422);

		assertThat(post(Map.of("text", OFFER, "url", "https://exemple.fr")).getStatusCode().value()).isEqualTo(422);
	}

	@Test
	void reanalysisReplacesTheTaskAndDeletionScrubsIt() {
		String id = (String) read(post(Map.of("text", OFFER)).getBody()).get("id");
		UUID firstTask = taskOf(id);

		assertThat(client().post().uri("/api/v1/offers/" + id + "/reanalyze").retrieve().toBodilessEntity()
			.getStatusCode().value()).isEqualTo(200);
		UUID secondTask = taskOf(id);
		assertThat(secondTask).isNotEqualTo(firstTask);
		assertThat(this.tasks.get(firstTask).status()).isEqualTo(AiTaskStatus.DEAD);

		assertThat(client().delete().uri("/api/v1/offers/" + id).retrieve().toBodilessEntity().getStatusCode().value())
			.isEqualTo(204);
		assertThat(this.tasks.get(secondTask).payloadJson()).isEqualTo("{}");
		assertThat(client().get().uri("/api/v1/offers/" + id).retrieve().toBodilessEntity().getStatusCode().value())
			.isEqualTo(404);
	}

	private UUID taskOf(String offerId) {
		return this.jdbc.sql("SELECT analysis_task_id FROM job_offer WHERE id = :id")
			.param("id", UUID.fromString(offerId))
			.query(UUID.class)
			.single();
	}

	private ResponseEntity<String> post(Map<String, String> body) {
		return client().post()
			.uri("/api/v1/offers")
			.contentType(MediaType.APPLICATION_JSON)
			.body(body)
			.retrieve()
			.toEntity(String.class);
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
