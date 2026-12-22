package dev.acip.profile;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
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
import org.junit.jupiter.api.io.TempDir;
import tools.jackson.databind.json.JsonMapper;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.SpringBootTest.WebEnvironment;
import org.springframework.context.annotation.Import;
import org.springframework.core.io.ByteArrayResource;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.util.LinkedMultiValueMap;
import org.springframework.web.client.RestClient;

import static org.assertj.core.api.Assertions.assertThat;

/** Parcours HTTP du profil : téléversement, extraction par le worker, brouillon, enregistrement, suppression. */
@Import(TestcontainersConfiguration.class)
@SpringBootTest(webEnvironment = WebEnvironment.RANDOM_PORT)
class ProfileApiTests {

	@TempDir
	static Path storage;

	@DynamicPropertySource
	static void storageDir(DynamicPropertyRegistry registry) {
		registry.add("acip.storage.dir", () -> storage.toString());
	}

	@Value("${local.server.port}")
	int port;

	@Autowired
	JsonMapper json;

	@Autowired
	AiTaskService tasks;

	@Autowired
	JdbcClient jdbc;

	@BeforeEach
	void cleanProfile() {
		this.jdbc.sql("DELETE FROM profile_question").update();
		this.jdbc.sql("DELETE FROM profile_document").update();
		this.jdbc.sql("DELETE FROM profile").update();
		this.jdbc.sql("DELETE FROM agent_run WHERE task_id IN (SELECT id FROM ai_task WHERE type = 'profile.extract')")
			.update();
		this.jdbc.sql("DELETE FROM ai_task WHERE type = 'profile.extract'").update();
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
	void documentIsExtractedByTheWorkerThenReviewedAndSaved() {
		Map<String, Object> uploaded = upload("SOURCE", "parcours.txt",
				"Alex Exemple, alex@example.org. Stage chez Démo SAS (2025-02 à 2025-07) : API Java."
					.getBytes(StandardCharsets.UTF_8));
		String documentId = (String) uploaded.get("id");
		assertThat(uploaded.get("version")).isEqualTo(1);
		assertThat(uploaded.get("active")).isEqualTo(true);
		assertThat(uploaded.get("extractionStatus")).isEqualTo("PENDING");
		assertThat(Files.exists(storage.resolve(documentId + ".txt"))).isTrue();

		// Le worker prend la tâche : le texte du document est dans la charge utile.
		AiTask leased = this.tasks.lease("w-test", List.of("profile.extract")).orElseThrow();
		Map<String, Object> payload = this.tasks.readJson(leased.payloadJson());
		assertThat(payload.get("documentId")).isEqualTo(documentId);
		assertThat((String) payload.get("text")).contains("Démo SAS");
		assertThat(payload.get("knownNames")).as("aucun nom connu avant le premier enregistrement").isEqualTo(List.of("", ""));
		Map<String, Object> experience = Map.of("company", "Démo SAS", "title", "Stagiaire développeur",
				"contractType", "STAGE", "startDate", "2025-02", "endDate", "2025-07", "missions",
				List.of("Développement d'API Java"));
		Map<String, Object> profile = Map.of("identity",
				Map.of("firstName", "Alex", "lastName", "Exemple", "email", "alex@example.org"), "experiences",
				List.of(experience), "skills", List.of(Map.of("name", "Java", "level", "AVANCE")));
		this.tasks.complete(leased.id(), leased.leaseToken(),
				Map.of("profile", profile, "questions", List.of("Quelles technologies utilisais-tu chez Démo SAS ?")),
				new RunMetadata("qwen3.5", null, "profile-extract.v1", null, 1000L, null, null));

		Map<String, Object> extraction = get("/api/v1/profile/documents/" + documentId + "/extraction");
		assertThat(extraction.get("status")).isEqualTo("DONE");
		Map<String, Object> draft = cast(extraction.get("draft"));
		Map<String, Object> draftExperience = cast(((List<?>) draft.get("experiences")).getFirst());
		assertThat(draftExperience.get("company")).isEqualTo("Démo SAS");
		assertThat(draftExperience.get("id")).as("chaque élément reçoit un identifiant").isNotNull();
		assertThat(cast(draftExperience.get("origin"))).containsEntry("type", "DOCUMENT")
			.containsEntry("documentId", documentId);
		assertThat((List<?>) get("/api/v1/profile/questions", List.class))
			.hasSize(1);

		// L'utilisateur relit le brouillon et l'enregistre.
		ResponseEntity<String> saved = client().put()
			.uri("/api/v1/profile")
			.contentType(MediaType.APPLICATION_JSON)
			.body(Map.of("data", draft, "version", 0))
			.retrieve()
			.toEntity(String.class);
		assertThat(saved.getStatusCode().value()).isEqualTo(200);
		Map<String, Object> savedBody = read(saved.getBody());
		assertThat(savedBody.get("version")).isEqualTo(1);
		List<Map<String, Object>> checks = castList(savedBody.get("checks"));
		assertThat(checks).extracting(c -> c.get("key")).contains("identity:phone", "preferences:rhythm");

		// Un second enregistrement fondé sur la version 0 est refusé : pas d'écrasement silencieux.
		assertThat(client().put()
			.uri("/api/v1/profile")
			.contentType(MediaType.APPLICATION_JSON)
			.body(Map.of("data", draft, "version", 0))
			.retrieve()
			.toBodilessEntity()
			.getStatusCode()
			.value()).isEqualTo(409);
	}

	@Test
	void anEmptyExperienceAndLanguagesAsSkillsAreReported() {
		Map<String, Object> experience = Map.of("company", "Démo SAS", "startDate", "2025-02", "missions",
				List.of("Missions non spécifiées dans le document"));
		Map<String, Object> data = Map.of("experiences", List.of(experience), "skills",
				List.of(Map.of("name", "Français")), "languages", List.of(Map.of("name", "Français")));
		int version = ((Number) get("/api/v1/profile").get("version")).intValue();
		String saved = client().put().uri("/api/v1/profile").contentType(MediaType.APPLICATION_JSON)
			.body(Map.of("data", data, "version", version)).retrieve().body(String.class);
		assertThat(castList(read(saved).get("checks"))).extracting(c -> (String) c.get("key"))
			.anyMatch(k -> k.startsWith("experience:") && k.endsWith(":title"))
			.anyMatch(k -> k.startsWith("experience:") && k.endsWith(":missions"))
			.contains("skills:none");
	}

	@Test
	void newVersionBecomesActiveAndDeletingErasesFileAndTaskData() {
		String v1 = (String) upload("SOURCE", "v1.txt", "Version 1 du parcours".getBytes(StandardCharsets.UTF_8))
			.get("id");
		String v2 = (String) upload("SOURCE", "v2.txt", "Version 2 du parcours".getBytes(StandardCharsets.UTF_8))
			.get("id");
		List<Map<String, Object>> versions = castList(get("/api/v1/profile/documents?kind=SOURCE", List.class));
		assertThat(versions).extracting(d -> d.get("version")).containsExactly(2, 1);
		assertThat(versions).extracting(d -> d.get("active")).containsExactly(true, false);

		UUID taskId = this.jdbc.sql("SELECT extraction_task_id FROM profile_document WHERE id = :id")
			.param("id", UUID.fromString(v2))
			.query(UUID.class)
			.single();
		assertThat(client().delete().uri("/api/v1/profile/documents/" + v2).retrieve().toBodilessEntity().getStatusCode()
			.value()).isEqualTo(204);

		assertThat(Files.exists(storage.resolve(v2 + ".txt"))).as("fichier effacé du disque").isFalse();
		AiTask scrubbed = this.tasks.get(taskId);
		assertThat(scrubbed.status()).isEqualTo(AiTaskStatus.DEAD);
		assertThat(scrubbed.payloadJson()).as("le texte du document est effacé de la file").isEqualTo("{}");
		List<Map<String, Object>> remaining = castList(get("/api/v1/profile/documents?kind=SOURCE", List.class));
		assertThat(remaining).extracting(d -> d.get("id")).containsExactly(v1);
		assertThat(remaining.getFirst().get("active")).as("la version restante redevient active").isEqualTo(true);
	}

	@Test
	void photoIsStoredAndServedAndBadFilesAreRefused() throws IOException {
		byte[] png = UploadReaderTests.png(300, 400);
		upload("PHOTO", "photo.png", png);
		ResponseEntity<byte[]> photo = client().get().uri("/api/v1/profile/photo").retrieve().toEntity(byte[].class);
		assertThat(photo.getStatusCode().value()).isEqualTo(200);
		assertThat(photo.getHeaders().getContentType()).isEqualTo(MediaType.IMAGE_PNG);
		assertThat(photo.getBody()).isEqualTo(png);

		assertThat(uploadStatus("SOURCE", "cv.pdf", "pas un pdf".getBytes(StandardCharsets.UTF_8))).isEqualTo(422);
		assertThat(uploadStatus("PHOTO", "photo.png", "texte".getBytes(StandardCharsets.UTF_8))).isEqualTo(422);
	}

	@Test
	void writesWithoutTheClientHeaderAreRefused() {
		RestClient bare = RestClient.builder()
			.baseUrl("http://127.0.0.1:" + this.port)
			.defaultStatusHandler(HttpStatusCode::isError, (request, response) -> {
			})
			.build();
		assertThat(bare.put()
			.uri("/api/v1/profile")
			.contentType(MediaType.APPLICATION_JSON)
			.body(Map.of("data", Map.of(), "version", 0))
			.retrieve()
			.toBodilessEntity()
			.getStatusCode()
			.value()).isEqualTo(403);
		assertThat(bare.get().uri("/api/v1/profile").retrieve().toBodilessEntity().getStatusCode().value())
			.isEqualTo(200);
	}

	private Map<String, Object> upload(String kind, String filename, byte[] content) {
		ResponseEntity<String> response = uploadRequest(kind, filename, content);
		assertThat(response.getStatusCode().value()).as(response.getBody()).isEqualTo(201);
		return read(response.getBody());
	}

	private int uploadStatus(String kind, String filename, byte[] content) {
		return uploadRequest(kind, filename, content).getStatusCode().value();
	}

	private ResponseEntity<String> uploadRequest(String kind, String filename, byte[] content) {
		LinkedMultiValueMap<String, Object> form = new LinkedMultiValueMap<>();
		form.add("kind", kind);
		form.add("file", new ByteArrayResource(content) {
			@Override
			public String getFilename() {
				return filename;
			}
		});
		return client().post()
			.uri("/api/v1/profile/documents")
			.contentType(MediaType.MULTIPART_FORM_DATA)
			.body(form)
			.retrieve()
			.toEntity(String.class);
	}

	private Map<String, Object> get(String uri) {
		return read(client().get().uri(uri).retrieve().body(String.class));
	}

	private <T> T get(String uri, Class<T> type) {
		return this.json.readValue(client().get().uri(uri).retrieve().body(String.class), type);
	}

	@SuppressWarnings("unchecked")
	private Map<String, Object> read(String body) {
		return this.json.readValue(body, Map.class);
	}

	@SuppressWarnings("unchecked")
	private static Map<String, Object> cast(Object value) {
		return (Map<String, Object>) value;
	}

	@SuppressWarnings("unchecked")
	private static List<Map<String, Object>> castList(Object value) {
		return (List<Map<String, Object>>) value;
	}
}
