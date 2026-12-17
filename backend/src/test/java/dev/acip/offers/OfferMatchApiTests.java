package dev.acip.offers;

import java.util.List;
import java.util.Map;

import dev.acip.TestcontainersConfiguration;
import dev.acip.aitasks.application.AiTaskService;
import dev.acip.aitasks.domain.AiTask;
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
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.web.client.RestClient;

import static org.assertj.core.api.Assertions.assertThat;

/** Correspondance profil/offre : calcul lancé seul, résultat repris, recalcul quand le profil change. */
@Import(TestcontainersConfiguration.class)
@SpringBootTest(webEnvironment = WebEnvironment.RANDOM_PORT)
class OfferMatchApiTests {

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
		this.jdbc.sql("DELETE FROM offer_match").update();
		this.jdbc.sql("DELETE FROM job_offer").update();
		this.jdbc.sql("DELETE FROM profile").update();
		this.jdbc
			.sql("DELETE FROM agent_run WHERE task_id IN (SELECT id FROM ai_task WHERE type IN ('offer.analyze', 'match.compute'))")
			.update();
		this.jdbc.sql("DELETE FROM ai_task WHERE type IN ('offer.analyze', 'match.compute')").update();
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
	void matchIsComputedForAnalysedOffersAndRecomputedWhenTheProfileChanges() {
		String id = analysedOffer();
		assertThat(match(id).get("status")).as("sans profil, pas de calcul").isEqualTo("NO_PROFILE");

		saveProfile(0);
		Map<String, Object> computing = match(id);
		assertThat(computing.get("status")).isEqualTo("COMPUTING");

		AiTask task = this.tasks.lease("w", List.of("match.compute")).orElseThrow();
		Map<String, Object> payload = this.tasks.readJson(task.payloadJson());
		assertThat(payload).containsKeys("profile", "analysis");
		this.tasks.complete(task.id(), task.leaseToken(),
				Map.of("scores", Map.of("fit", 72), "priority", "HAUTE", "matrix", List.of()),
				new RunMetadata("embeddinggemma", null, "match.v1", null, 300L, null, null));

		Map<String, Object> done = match(id);
		assertThat(done.get("status")).isEqualTo("DONE");
		assertThat(done.get("fit")).isEqualTo(72);
		assertThat(done.get("priority")).isEqualTo("HAUTE");
		assertThat(this.tasks.get(task.id()).payloadJson()).as("copie du profil effacée").isEqualTo("{}");
		Map<String, Object> summary = cast(((List<?>) this.json
			.readValue(client().get().uri("/api/v1/offers").retrieve().body(String.class), List.class)).getFirst());
		assertThat(summary.get("fit")).isEqualTo(72);

		saveProfile(1);
		Map<String, Object> stale = match(id);
		assertThat(stale.get("status")).as("profil modifié : nouveau calcul").isEqualTo("COMPUTING");
		assertThat(stale.get("stale")).isEqualTo(true);
		assertThat(stale.get("fit")).as("l'ancien score reste visible pendant le calcul").isEqualTo(72);
	}

	private String analysedOffer() {
		String body = client().post()
			.uri("/api/v1/offers")
			.contentType(MediaType.APPLICATION_JSON)
			.body(Map.of("text", OfferApiTests.OFFER))
			.retrieve()
			.body(String.class);
		String id = (String) cast(this.json.readValue(body, Map.class)).get("id");
		AiTask analysis = this.tasks.lease("w", List.of("offer.analyze")).orElseThrow();
		this.tasks.complete(analysis.id(), analysis.leaseToken(),
				Map.of("analysis", Map.of("title", "Développeur Java", "contractType", "ALTERNANCE", "requirements",
						List.of(Map.of("text", "Java", "category", "TECHNIQUE", "mandatory", true, "importance", 3)))),
				new RunMetadata("qwen3.5", null, "offer-analyze.v1", null, 1000L, null, null));
		return id;
	}

	private void saveProfile(int version) {
		assertThat(client().put()
			.uri("/api/v1/profile")
			.contentType(MediaType.APPLICATION_JSON)
			.body(Map.of("data", Map.of("skills", List.of(Map.of("name", "Java"))), "version", version))
			.retrieve()
			.toBodilessEntity()
			.getStatusCode()
			.value()).isEqualTo(200);
	}

	private Map<String, Object> match(String offerId) {
		Map<String, Object> detail = cast(
				this.json.readValue(client().get().uri("/api/v1/offers/" + offerId).retrieve().body(String.class), Map.class));
		return cast(detail.get("match"));
	}

	@SuppressWarnings("unchecked")
	private static Map<String, Object> cast(Object value) {
		return (Map<String, Object>) value;
	}
}
