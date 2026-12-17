package dev.acip;

import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.SpringBootTest.WebEnvironment;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.MediaType;
import org.springframework.web.client.RestClient;

import static org.assertj.core.api.Assertions.assertThat;

/** Parcours HTTP réel : protection de /internal/** et cycle complet d'une tâche entre backend et worker. */
@Import(TestcontainersConfiguration.class)
@SpringBootTest(webEnvironment = WebEnvironment.RANDOM_PORT, properties = "acip.internal.token=test-token")
class InternalApiHttpTests {

	private static final String TOKEN_HEADER = "X-Acip-Worker-Token";

	@Value("${local.server.port}")
	int port;

	@Autowired
	JsonMapper json;

	private RestClient client() {
		return RestClient.builder().baseUrl("http://127.0.0.1:" + this.port).build();
	}

	@Test
	void internalApiRejectsMissingOrWrongToken() {
		assertThat(post("/internal/ai-tasks/lease", null, lease())).isEqualTo(HttpStatusCode.valueOf(401));
		assertThat(post("/internal/ai-tasks/lease", "faux", lease())).isEqualTo(HttpStatusCode.valueOf(401));
		assertThat(post("/internal/ai-tasks/lease", "test-token", Map.of("workerId", "w1", "types", List.of("rien"))))
			.isEqualTo(HttpStatusCode.valueOf(204));
	}

	@Test
	void taskGoesFromEnqueueToDoneOverHttp() {
		String key = "http-" + System.nanoTime();
		Map<String, Object> created = body(client().post()
			.uri("/api/v1/ai-tasks")
			.header("X-Requested-By", "acip")
			.contentType(MediaType.APPLICATION_JSON)
			.body(Map.of("type", "http.flow", "payload", Map.of("role", "extraction"), "priority", 0,
					"idempotencyKey", key))
			.retrieve()
			.body(String.class));
		String id = (String) created.get("id");
		assertThat(created.get("status")).isEqualTo("PENDING");

		Map<String, Object> leased = body(client().post()
			.uri("/internal/ai-tasks/lease")
			.header(TOKEN_HEADER, "test-token")
			.contentType(MediaType.APPLICATION_JSON)
			.body(Map.of("workerId", "w-http", "types", List.of("http.flow")))
			.retrieve()
			.body(String.class));
		assertThat(leased.get("id")).isEqualTo(id);
		assertThat(leased.get("payload")).isEqualTo(Map.of("role", "extraction"));

		Map<String, Object> complete = Map.of("leaseToken", leased.get("leaseToken"), "result",
				Map.of("answer", "READY"), "run",
				Map.of("model", "qwen3.5", "startedAt", "2026-12-16T10:42:07Z", "durationMs", 1200));
		assertThat(post("/internal/ai-tasks/" + id + "/complete", "test-token", complete))
			.isEqualTo(HttpStatusCode.valueOf(204));
		assertThat(post("/internal/ai-tasks/" + id + "/complete", "test-token", complete))
			.as("un second résultat pour la même tâche est refusé")
			.isEqualTo(HttpStatusCode.valueOf(409));

		Map<String, Object> done = body(client().get().uri("/api/v1/ai-tasks/" + id).retrieve().body(String.class));
		assertThat(done.get("status")).isEqualTo("DONE");
		assertThat(done.get("result")).isEqualTo(Map.of("answer", "READY"));
	}

	private static Map<String, Object> lease() {
		return Map.of("workerId", "w1", "types", List.of("llm.ping"));
	}

	private HttpStatusCode post(String uri, String token, Object body) {
		RestClient.RequestBodySpec request = client().post().uri(uri).contentType(MediaType.APPLICATION_JSON);
		if (token != null) {
			request = request.header(TOKEN_HEADER, token);
		}
		return request.body(body).exchange((req, res) -> res.getStatusCode());
	}

	@SuppressWarnings("unchecked")
	private Map<String, Object> body(String value) {
		return this.json.readValue(value, Map.class);
	}
}
