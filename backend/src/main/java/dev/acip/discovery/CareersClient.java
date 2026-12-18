package dev.acip.discovery;

import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;

import dev.acip.discovery.LbaClient.Job;
import org.jsoup.Jsoup;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;

/**
 * Offres publiées par les sites carrières qui exposent une API publique de diffusion d'offres, prévue pour être
 * lue par des tiers : Greenhouse (Job Board API), Lever (Postings API), SmartRecruiters (Posting API). Les autres
 * ATS (Workday, SuccessFactors, Taleo…) n'offrent pas d'accès public documenté : l'entreprise reste suivie par
 * les alertes e-mail et La bonne alternance.
 */
@Component
public class CareersClient {

	private final RestClient http;

	private final JsonMapper json;

	public CareersClient(JsonMapper json) {
		var factory = new SimpleClientHttpRequestFactory();
		factory.setConnectTimeout(Duration.ofSeconds(10));
		factory.setReadTimeout(Duration.ofSeconds(60));
		this.http = RestClient.builder()
			.requestFactory(factory)
			.defaultHeader("User-Agent", "ACIP (usage personnel, recherche d'alternance)")
			.build();
		this.json = json;
	}

	public List<Job> fetch(String kind, String atsId, String company) {
		String id = URLEncoder.encode(atsId, StandardCharsets.UTF_8);
		return switch (kind) {
			case "GREENHOUSE" -> greenhouse(read("https://boards-api.greenhouse.io/v1/boards/" + id + "/jobs?content=true"), company);
			case "LEVER" -> lever(read("https://api.lever.co/v0/postings/" + id + "?mode=json"), company);
			case "SMARTRECRUITERS" -> smartRecruiters(read("https://api.smartrecruiters.com/v1/companies/" + id + "/postings?limit=100"), company, atsId);
			default -> throw new IllegalArgumentException("ATS non pris en charge : " + kind);
		};
	}

	private JsonNode read(String url) {
		String body = this.http.get().uri(java.net.URI.create(url)).retrieve().body(String.class);
		return this.json.readTree(body == null ? "{}" : body);
	}

	static List<Job> greenhouse(JsonNode root, String company) {
		List<Job> jobs = new ArrayList<>();
		for (JsonNode j : root.path("jobs")) {
			jobs.add(job("gh-" + j.path("id").asString(""), j.path("title").asString(""), company,
					j.path("location").path("name").asString(null), j.path("absolute_url").asString(null),
					j.path("updated_at").asString(null), html(Jsoup.parse(j.path("content").asString("")).text())));
		}
		return jobs;
	}

	static List<Job> lever(JsonNode root, String company) {
		List<Job> jobs = new ArrayList<>();
		for (JsonNode j : root) {
			StringBuilder text = new StringBuilder(j.path("descriptionPlain").asString(""));
			for (JsonNode list : j.path("lists")) {
				text.append("\n\n").append(list.path("text").asString("")).append("\n")
					.append(html(list.path("content").asString("")));
			}
			text.append("\n\n").append(j.path("additionalPlain").asString(""));
			JsonNode c = j.path("categories");
			String location = c.path("location").asString(null);
			jobs.add(new Job("lever-" + j.path("id").asString(""), j.path("text").asString(""), company, location,
					c.path("commitment").asString(""), null, null, null, j.path("hostedUrl").asString(null),
					j.path("createdAt").isNumber() ? java.time.Instant.ofEpochMilli(j.path("createdAt").asLong()).toString() : null,
					text.toString().strip(), List.of(), null));
		}
		return jobs;
	}

	static List<Job> smartRecruiters(JsonNode root, String company, String companyId) {
		List<Job> jobs = new ArrayList<>();
		for (JsonNode j : root.path("content")) {
			JsonNode loc = j.path("location");
			String location = String.join(", ", java.util.stream.Stream.of(loc.path("city").asString(null),
					loc.path("region").asString(null), loc.path("country").asString(null)).filter(x -> x != null && !x.isBlank()).toList());
			String id = j.path("id").asString("");
			jobs.add(new Job("sr-" + id, j.path("name").asString(""), company, location,
					j.path("typeOfEmployment").path("label").asString(""), null, null, null,
					"https://jobs.smartrecruiters.com/" + companyId + "/" + id, j.path("releasedDate").asString(null),
					j.path("name").asString(""), List.of(), null));
		}
		return jobs;
	}

	/** SmartRecruiters ne donne le texte de l'annonce que dans le détail : lu seulement pour les offres retenues. */
	public Job withDetails(Job job, String atsId) {
		if (!job.id().startsWith("sr-")) {
			return job;
		}
		JsonNode d = read("https://api.smartrecruiters.com/v1/companies/" + URLEncoder.encode(atsId, StandardCharsets.UTF_8)
				+ "/postings/" + URLEncoder.encode(job.id().substring(3), StandardCharsets.UTF_8));
		StringBuilder text = new StringBuilder();
		for (String section : List.of("companyDescription", "jobDescription", "qualifications", "additionalInformation")) {
			JsonNode s = d.path("jobAd").path("sections").path(section);
			if (s.path("text").isString()) {
				text.append(s.path("title").asString("")).append("\n").append(html(s.path("text").asString(""))).append("\n\n");
			}
		}
		return new Job(job.id(), job.title(), job.company(), job.address(), job.contractTypes(), null, null, null,
				job.applyUrl(), job.publishedAt(), text.toString().strip(), List.of(), null);
	}

	private static Job job(String id, String title, String company, String location, String url, String published,
			String description) {
		return new Job(id, title, company, location, "", null, null, null, url, published, description, List.of(), null);
	}

	private static String html(String content) {
		return Jsoup.parse(content).wholeText().replaceAll("[ \\t]+", " ").replaceAll("\\n{3,}", "\n\n").strip();
	}
}
