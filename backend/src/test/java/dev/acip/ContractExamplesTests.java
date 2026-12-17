package dev.acip;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.TreeSet;

import dev.acip.aitasks.api.WorkerContracts;
import dev.acip.models.domain.ModelRecords;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.json.JsonMapper;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Les exemples de contracts/examples sont la référence commune : le worker Python les valide contre le schéma,
 * et le backend doit les lire sans perte de champ.
 */
class ContractExamplesTests {

	private static final Path EXAMPLES = Path.of("..", "contracts", "examples");

	private static final Map<String, Class<?>> TYPES = Map.of(
			"LeasedTask", WorkerContracts.LeasedTask.class,
			"CompleteRequest", WorkerContracts.CompleteRequest.class,
			"FailRequest", WorkerContracts.FailRequest.class,
			"ModelBenchmarkResult", ModelRecords.ModelBenchmarkResult.class);

	private final JsonMapper strict = JsonMapper.builder()
		.enable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES)
		.build();

	@Test
	void everyExampleIsReadByTheBackendWithoutLosingAField() throws IOException {
		try (var files = Files.list(EXAMPLES)) {
			var examples = files.filter(p -> p.toString().endsWith(".json")).toList();
			assertThat(examples).isNotEmpty();
			for (Path example : examples) {
				String name = example.getFileName().toString().replace(".json", "");
				Class<?> type = TYPES.get(name);
				assertThat(type).as("type Java associé à " + name).isNotNull();

				String original = Files.readString(example);
				Object parsed = this.strict.readValue(original, type);
				Map<?, ?> before = this.strict.readValue(original, Map.class);
				Map<?, ?> after = this.strict.readValue(this.strict.writeValueAsString(parsed), Map.class);
				assertThat(new TreeSet<>(after.keySet())).as(name).isEqualTo(new TreeSet<>(before.keySet()));
			}
		}
	}
}
