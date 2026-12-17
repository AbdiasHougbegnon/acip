package dev.acip.models.infrastructure;

import java.sql.Array;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.OffsetDateTime;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import dev.acip.models.domain.ModelRecords.ModelBenchmarkResult;
import dev.acip.models.domain.ModelRecords.ModelInventoryItem;
import dev.acip.models.domain.ModelRecords.ModelRoute;
import dev.acip.models.domain.ModelRecords.StoredBenchmark;
import tools.jackson.databind.json.JsonMapper;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

@Repository
public class JdbcModelStore {

	private final JdbcClient jdbc;

	private final JsonMapper json;

	public JdbcModelStore(JdbcClient jdbc, JsonMapper json) {
		this.jdbc = jdbc;
		this.json = json;
	}

	public List<ModelRoute> routes() {
		return this.jdbc.sql("SELECT role, model, options::text AS options FROM model_route ORDER BY role")
			.query((rs, i) -> new ModelRoute(rs.getString("role"), rs.getString("model"), map(rs.getString("options"))))
			.list();
	}

	public void upsertRoute(ModelRoute route) {
		this.jdbc.sql("""
				INSERT INTO model_route (role, model, options) VALUES (:role, :model, CAST(:options AS jsonb))
				ON CONFLICT (role) DO UPDATE SET model = EXCLUDED.model, options = EXCLUDED.options, updated_at = now()
				""")
			.param("role", route.role())
			.param("model", route.model())
			.param("options", this.json.writeValueAsString(route.options() == null ? Map.of() : route.options()))
			.update();
	}

	/** Remplace l'inventaire par ce que le worker voit dans Ollama (appel dans une transaction). */
	public void replaceInventory(List<ModelInventoryItem> items) {
		this.jdbc.sql("DELETE FROM model_inventory").update();
		for (ModelInventoryItem item : items) {
			this.jdbc.sql("""
					INSERT INTO model_inventory (name, digest, size_bytes, parameter_size, quantization, family,
					                             capabilities, context_length, loaded)
					VALUES (:name, :digest, :size, :params, :quant, :family, :caps, :ctx, :loaded)
					""")
				.param("name", item.name())
				.param("digest", item.digest())
				.param("size", item.sizeBytes())
				.param("params", item.parameterSize())
				.param("quant", item.quantization())
				.param("family", item.family())
				.param("caps", item.capabilities() == null ? new String[0] : item.capabilities().toArray(String[]::new))
				.param("ctx", item.contextLength())
				.param("loaded", item.loaded())
				.update();
		}
	}

	public List<ModelInventoryItem> inventory() {
		return this.jdbc.sql("SELECT * FROM model_inventory ORDER BY name").query(JdbcModelStore::inventoryItem).list();
	}

	public void insertBenchmark(ModelBenchmarkResult r) {
		this.jdbc.sql("""
				INSERT INTO model_benchmark (id, model, model_digest, role, prompt_version, output_tokens_per_second,
				                             prompt_tokens_per_second, ttft_ms, load_ms, total_ms, json_valid, passed,
				                             notes, machine)
				VALUES (:id, :model, :digest, :role, :promptVersion, :outTps, :promptTps, :ttft, :load, :total,
				        :jsonValid, :passed, :notes, CAST(:machine AS jsonb))
				""")
			.param("id", UUID.randomUUID())
			.param("model", r.model())
			.param("digest", r.modelDigest())
			.param("role", r.role())
			.param("promptVersion", r.promptVersion())
			.param("outTps", r.outputTokensPerSecond())
			.param("promptTps", r.promptTokensPerSecond())
			.param("ttft", r.ttftMs())
			.param("load", r.loadMs())
			.param("total", r.totalMs())
			.param("jsonValid", r.jsonValid())
			.param("passed", r.passed())
			.param("notes", r.notes())
			.param("machine", this.json.writeValueAsString(r.machine() == null ? Map.of() : r.machine()))
			.update();
	}

	/** Dernière mesure par couple (modèle, rôle). */
	public List<StoredBenchmark> latestBenchmarks() {
		return this.jdbc.sql("""
				SELECT DISTINCT ON (model, role) *, machine::text AS machine_json
				  FROM model_benchmark
				 ORDER BY model, role, measured_at DESC
				""")
			.query((rs, i) -> new StoredBenchmark(new ModelBenchmarkResult(rs.getString("model"),
					rs.getString("model_digest"), rs.getString("role"), rs.getString("prompt_version"),
					rs.getObject("output_tokens_per_second", Double.class),
					rs.getObject("prompt_tokens_per_second", Double.class), rs.getObject("ttft_ms", Long.class),
					rs.getObject("load_ms", Long.class), rs.getLong("total_ms"),
					rs.getObject("json_valid", Boolean.class), rs.getBoolean("passed"), rs.getString("notes"),
					map(rs.getString("machine_json"))),
					rs.getObject("measured_at", OffsetDateTime.class).toInstant()))
			.list();
	}

	@SuppressWarnings("unchecked")
	private Map<String, Object> map(String value) {
		return value == null ? Map.of() : this.json.readValue(value, Map.class);
	}

	private static ModelInventoryItem inventoryItem(ResultSet rs, int rowNum) throws SQLException {
		Array caps = rs.getArray("capabilities");
		List<String> capabilities = caps == null ? List.of() : Arrays.asList((String[]) caps.getArray());
		return new ModelInventoryItem(rs.getString("name"), rs.getString("digest"), rs.getLong("size_bytes"),
				rs.getString("parameter_size"), rs.getString("quantization"), rs.getString("family"), capabilities,
				rs.getObject("context_length", Integer.class), rs.getBoolean("loaded"));
	}
}
