package dev.acip.monitoring;

import java.util.Map;
import java.util.UUID;

import dev.acip.TestcontainersConfiguration;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.SpringBootTest.WebEnvironment;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpStatusCode;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.web.client.RestClient;

import static org.assertj.core.api.Assertions.assertThat;

/** File des échecs : une tâche abandonnée se relance ; une tâche dont les données ont été effacées, non. */
@Import(TestcontainersConfiguration.class)
@SpringBootTest(webEnvironment = WebEnvironment.RANDOM_PORT)
class MonitoringTests {

	@Value("${local.server.port}")
	int port;

	@Autowired
	JdbcClient jdbc;

	@Autowired
	JsonMapper json;

	private UUID dead(String payload) {
		UUID id = UUID.randomUUID();
		this.jdbc.sql("""
				INSERT INTO ai_task (id, type, status, idempotency_key, payload, attempts, max_attempts, last_error)
				VALUES (:id, 'monitoring.test', 'DEAD', :key, CAST(:payload AS jsonb), 5, 5, 'Mémoire insuffisante')""")
			.param("id", id)
			.param("key", id.toString())
			.param("payload", payload)
			.update();
		return id;
	}

	@Test
	void aDeadTaskIsListedAndCanBeRetriedOnceItsDataStillExists() {
		UUID retryable = dead("{\"x\":1}");
		UUID scrubbed = dead("{}");
		RestClient client = RestClient.builder()
			.baseUrl("http://127.0.0.1:" + this.port)
			.defaultHeader("X-Requested-By", "acip")
			.defaultStatusHandler(HttpStatusCode::isError, (request, response) -> {
			})
			.build();
		Map<?, ?> overview = this.json.readValue(client.get().uri("/api/v1/monitoring").retrieve().body(String.class), Map.class);
		assertThat(((Map<?, ?>) overview.get("counts")).get("dead")).isEqualTo(1);
		assertThat(client.post().uri("/api/v1/monitoring/tasks/" + retryable + "/retry").retrieve().toBodilessEntity()
			.getStatusCode().value()).isEqualTo(204);
		assertThat(this.jdbc.sql("SELECT status FROM ai_task WHERE id = :id").param("id", retryable).query(String.class).single())
			.isEqualTo("PENDING");
		assertThat(client.post().uri("/api/v1/monitoring/tasks/" + scrubbed + "/retry").retrieve().toBodilessEntity()
			.getStatusCode().value()).isEqualTo(422);
		this.jdbc.sql("DELETE FROM ai_task WHERE type = 'monitoring.test'").update();
	}
}
