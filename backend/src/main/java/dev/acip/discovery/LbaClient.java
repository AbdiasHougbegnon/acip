package dev.acip.discovery;

import java.util.ArrayList;
import java.util.List;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpHeaders;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import org.springframework.web.util.UriBuilder;

/**
 * Client de l'API publique « La bonne alternance » (api.apprentissage.beta.gouv.fr, route GET /job/v1/search).
 *
 * <p>Accès autorisé par une clé d'API personnelle (compte gratuit), en en-tête {@code Authorization: Bearer}.
 * Limite publiée : 60 appels par minute ; la collecte en fait un toutes les deux heures. Usage réservé aux services
 * gratuits pour les candidats, ce qui est le cas ici (usage personnel). Contrat lu dans la spécification OpenAPI
 * publiée le 18/12/2026.
 */
@Component
public class LbaClient {

	public record Job(String id, String title, String company, String address, String contractTypes, String start,
			Integer durationMonths, String remote, String applyUrl, String publishedAt, String description,
			List<String> skills, String targetDiploma) {
	}

	public record Search(String romes, List<String> departements, String targetDiplomaLevel) {
	}

	private final RestClient http;

	private final String token;

	private final JsonMapper json;

	public LbaClient(JsonMapper json,
			@Value("${acip.lba.base-url:https://api.apprentissage.beta.gouv.fr/api}") String baseUrl,
			@Value("${acip.lba.token:}") String token) {
		var factory = new org.springframework.http.client.SimpleClientHttpRequestFactory();
		factory.setConnectTimeout(java.time.Duration.ofSeconds(10));
		factory.setReadTimeout(java.time.Duration.ofSeconds(60));
		this.http = RestClient.builder().baseUrl(baseUrl).requestFactory(factory).build();
		this.token = token;
		this.json = json;
	}

	public boolean configured() {
		return !this.token.isBlank();
	}

	public List<Job> search(Search search) {
		String body = this.http.get()
			.uri(b -> uri(b, search))
			.header(HttpHeaders.AUTHORIZATION, "Bearer " + this.token)
			.header(HttpHeaders.ACCEPT, "application/json")
			.retrieve()
			.body(String.class);
		return parse(this.json.readTree(body == null ? "{}" : body));
	}

	private static java.net.URI uri(UriBuilder b, Search search) {
		b.path("/job/v1/search");
		if (search.romes() != null && !search.romes().isBlank()) {
			b.queryParam("romes", search.romes());
		}
		if (search.targetDiplomaLevel() != null && !search.targetDiplomaLevel().isBlank()) {
			b.queryParam("target_diploma_level", search.targetDiplomaLevel());
		}
		for (String d : search.departements() == null ? List.<String>of() : search.departements()) {
			b.queryParam("departements", d);
		}
		return b.build();
	}

	static List<Job> parse(JsonNode root) {
		List<Job> jobs = new ArrayList<>();
		for (JsonNode j : root.path("jobs")) {
			JsonNode id = j.path("identifier");
			String external = text(id, "id") != null ? text(id, "id")
					: text(id, "partner_label") + ":" + text(id, "partner_job_id");
			JsonNode workplace = j.path("workplace");
			String company = text(workplace, "brand") != null ? text(workplace, "brand")
					: text(workplace, "name") != null ? text(workplace, "name") : text(workplace, "legal_name");
			JsonNode contract = j.path("contract");
			List<String> types = new ArrayList<>();
			contract.path("type").forEach(t -> types.add(t.asString("")));
			JsonNode offer = j.path("offer");
			List<String> skills = new ArrayList<>();
			offer.path("desired_skills").forEach(s -> skills.add(s.asString("")));
			offer.path("to_be_acquired_skills").forEach(s -> skills.add(s.asString("")));
			JsonNode diploma = offer.path("target_diploma");
			jobs.add(new Job(external, text(offer, "title"), company, text(workplace.path("location"), "address"),
					String.join(", ", types), text(contract, "start"),
					contract.path("duration").isNumber() ? contract.path("duration").asInt() : null, text(contract, "remote"),
					text(j.path("apply"), "url"), text(offer.path("publication"), "creation"), text(offer, "description"),
					skills.stream().filter(s -> !s.isBlank()).toList(),
					diploma.isObject() ? text(diploma, "label") : null));
		}
		return jobs;
	}

	/** Texte de l'offre tel que l'analyse le lit : les champs structurés puis la description. */
	static String asText(Job job) {
		StringBuilder t = new StringBuilder();
		line(t, "Intitulé", job.title());
		line(t, "Entreprise", job.company());
		line(t, "Lieu", job.address());
		line(t, "Contrat", job.contractTypes().isBlank() ? "Alternance" : "Alternance (" + job.contractTypes() + ")");
		line(t, "Début", job.start());
		line(t, "Durée (mois)", job.durationMonths() == null ? null : job.durationMonths().toString());
		line(t, "Télétravail", job.remote());
		line(t, "Diplôme visé", job.targetDiploma());
		line(t, "Publiée le", job.publishedAt());
		line(t, "Candidature", job.applyUrl());
		if (!job.skills().isEmpty()) {
			t.append("Compétences : ").append(String.join(", ", job.skills())).append('\n');
		}
		t.append('\n').append(job.description() == null ? "" : job.description());
		return t.toString();
	}

	private static void line(StringBuilder t, String label, String value) {
		if (value != null && !value.isBlank()) {
			t.append(label).append(" : ").append(value).append('\n');
		}
	}

	private static String text(JsonNode node, String field) {
		JsonNode v = node.path(field);
		return v.isMissingNode() || v.isNull() || v.asString("").isBlank() ? null : v.asString("").strip();
	}
}
