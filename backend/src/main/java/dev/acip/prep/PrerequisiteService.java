package dev.acip.prep;

import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.text.Normalizer;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import dev.acip.cv.application.CvService;
import dev.acip.cv.application.CvService.CvVersion;
import dev.acip.offers.application.OfferMatchService;
import dev.acip.offers.application.OfferService;
import dev.acip.offers.domain.JobOffer;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;

/**
 * « Prérequis à maîtriser avant l'entretien » : calculés par le code, sans modèle, à partir de l'offre, de la
 * comparaison avec le profil et du dernier CV. Distinct de la génération et de l'optimisation ATS, et instantané.
 *
 * <p>Ce que le CV affirme sans preuve dans le profil (« ajouté au CV ») passe en tête : le recruteur peut interroger
 * sur tout ce que le CV dit. Viennent ensuite les exigences obligatoires non prouvées, puis le reste de l'offre.
 */
@Service
public class PrerequisiteService {

	public enum Group {
		IMPERATIF, APPROFONDIR, COMPLEMENTAIRE
	}

	public record Resource(String label, String url) {
	}

	public record Prerequisite(String key, String name, String description, Group group, String importance,
			String expectedLevel, String candidateLevel, String gap, String priority, List<Resource> resources,
			boolean done) {
	}

	public record Prerequisites(UUID offerId, Integer cvVersion, int total, int done, int progress,
			List<Prerequisite> items) {
	}

	private static final Set<String> SKIPPED = Set.of("DIPLOME");

	private final OfferService offers;

	private final OfferMatchService matches;

	private final CvService cvs;

	private final JdbcClient jdbc;

	private final JsonMapper json;

	public PrerequisiteService(OfferService offers, OfferMatchService matches, CvService cvs, JdbcClient jdbc,
			JsonMapper json) {
		this.offers = offers;
		this.matches = matches;
		this.cvs = cvs;
		this.jdbc = jdbc;
		this.json = json;
	}

	public Prerequisites forOffer(UUID offerId) {
		JobOffer offer = this.offers.get(offerId);
		JsonNode analysis = offer.analysisJson() == null ? this.json.createObjectNode() : this.json.readTree(offer.analysisJson());
		JsonNode match = this.matches.forOffer(offer).map(OfferMatchService.Match::result).orElse(null);
		CvVersion cv = this.cvs.list(offerId)
			.stream()
			.filter(v -> !v.lab() && v.cv() != null && ("READY".equals(v.status()) || "BLOCKED".equals(v.status())))
			.findFirst()
			.orElse(null);
		Map<String, Builder> items = new LinkedHashMap<>();

		// 1. Ce que le CV affirme sans preuve : à maîtriser impérativement.
		if (cv != null) {
			for (JsonNode added : cv.cv().path("added")) {
				List<String> names = new ArrayList<>();
				if ("COMPETENCE".equals(added.path("kind").asString(""))) {
					names.add(added.path("text").asString(""));
				}
				added.path("terms").forEach(t -> names.add(t.asString("")));
				for (String name : names) {
					if (!name.isBlank()) {
						item(items, name).added(added.path("kind").asString("").equals("MISSION")
								? "Réalisation ajoutée au CV : « " + added.path("text").asString("") + " »"
								: "Compétence ajoutée au CV, à confirmer");
					}
				}
			}
		}
		// 2. Exigences de l'offre, avec le niveau prouvé par le profil.
		JsonNode matrix = match == null ? null : match.path("matrix");
		if (matrix != null) {
			for (JsonNode row : matrix) {
				String category = row.path("category").asString("");
				if (SKIPPED.contains(category)) {
					continue;
				}
				List<String> found = new ArrayList<>();
				row.path("found").forEach(f -> found.add(f.asString("")));
				String name = shortName(row.path("requirement").asString(""));
				item(items, name).requirement(row.path("requirement").asString(""), category,
						row.path("mandatory").asBoolean(false), row.path("importance").asInt(1),
						row.path("level").asString("ABSENT"));
			}
		}
		else {
			for (JsonNode r : analysis.path("requirements")) {
				if (!SKIPPED.contains(r.path("category").asString(""))) {
					item(items, shortName(r.path("text").asString(""))).requirement(r.path("text").asString(""),
							r.path("category").asString(""), r.path("mandatory").asBoolean(false),
							r.path("importance").asInt(1), "INCONNU");
				}
			}
		}
		// 3. Mots-clés techniques de l'offre pas encore listés : connaissances complémentaires.
		for (JsonNode k : analysis.path("keywords")) {
			String term = k.path("term").asString("");
			if (!term.isBlank() && items.keySet().stream().noneMatch(key -> key.contains(fold(term)))
					&& k.path("weight").asInt(1) >= 3) {
				item(items, term).keyword(k.path("weight").asInt(1), k.path("mandatory").asBoolean(false));
			}
		}

		Map<String, Boolean> progress = new LinkedHashMap<>();
		this.jdbc.sql("SELECT item_key, done FROM prep_progress WHERE offer_id = :offer")
			.param("offer", offerId)
			.query((rs, i) -> Map.entry(rs.getString("item_key"), rs.getBoolean("done")))
			.list()
			.forEach(e -> progress.put(e.getKey(), e.getValue()));
		List<Prerequisite> list = items.values()
			.stream()
			.map(b -> b.build(progress.getOrDefault(b.key, false)))
			.sorted(Comparator.comparing(Prerequisite::group).thenComparing(p -> rank(p.priority())))
			.toList();
		int done = (int) list.stream().filter(Prerequisite::done).count();
		return new Prerequisites(offerId, cv == null ? null : cv.version(), list.size(), done,
				list.isEmpty() ? 0 : Math.round(100f * done / list.size()), list);
	}

	public Prerequisites mark(UUID offerId, String key, boolean done) {
		this.offers.get(offerId);
		this.jdbc.sql("""
				INSERT INTO prep_progress (offer_id, item_key, done) VALUES (:offer, :key, :done)
				ON CONFLICT (offer_id, item_key) DO UPDATE SET done = :done, updated_at = now()""")
			.param("offer", offerId)
			.param("key", key)
			.param("done", done)
			.update();
		return forOffer(offerId);
	}

	private static int rank(String priority) {
		return switch (priority) {
			case "Élevée" -> 0;
			case "Moyenne" -> 1;
			default -> 2;
		};
	}

	private static Builder item(Map<String, Builder> items, String name) {
		return items.computeIfAbsent(fold(name), k -> new Builder(k, name.strip()));
	}

	/** « Maîtriser les bases réseau (TCP/IP, DNS) » reste lisible ; une phrase très longue est raccourcie. */
	static String shortName(String requirement) {
		String text = requirement.strip().replaceAll("\\s+", " ");
		return text.length() <= 90 ? text : text.substring(0, 87).replaceAll("\\s+\\S*$", "") + "…";
	}

	static String fold(String text) {
		return Normalizer.normalize(text, Normalizer.Form.NFKD)
			.replaceAll("\\p{M}", "")
			.toLowerCase(Locale.ROOT)
			.replaceAll("[^a-z0-9+#.]+", " ")
			.strip();
	}

	private static final class Builder {

		final String key;

		final String name;

		String description;

		String added;

		String category = "";

		boolean mandatory;

		int importance;

		String level;

		Builder(String key, String name) {
			this.key = key;
			this.name = name;
		}

		Builder added(String note) {
			this.added = note;
			return this;
		}

		Builder requirement(String text, String category, boolean mandatory, int importance, String level) {
			this.description = text;
			this.category = category;
			this.mandatory |= mandatory;
			this.importance = Math.max(this.importance, importance);
			this.level = level;
			return this;
		}

		Builder keyword(int weight, boolean mandatory) {
			this.description = "Mot-clé de l'offre (poids " + weight + "/10)";
			this.mandatory |= mandatory;
			this.importance = Math.max(this.importance, weight >= 7 ? 3 : weight >= 5 ? 2 : 1);
			return this;
		}

		Prerequisite build(boolean done) {
			boolean behavioural = "COMPORTEMENTALE".equals(this.category);
			String candidate;
			String gap;
			if (this.added != null) {
				candidate = "Affirmé par le CV, pas encore prouvé par ton profil";
				gap = "Savoir l'expliquer avec un exemple concret";
			}
			else if (this.level == null) {
				candidate = "Non évalué";
				gap = "Notions à vérifier";
			}
			else {
				candidate = switch (this.level) {
					case "EXACT" -> "Prouvé par ton parcours";
					case "PARTIEL" -> "En partie prouvé";
					case "INDIRECT" -> "Compétence voisine";
					case "INCONNU" -> behavioural ? "À illustrer par un exemple" : "Non évalué";
					default -> "Absent de ton profil";
				};
				gap = switch (this.level) {
					case "EXACT" -> "Réviser et préparer un exemple";
					case "PARTIEL" -> "Compléter les points manquants";
					case "INDIRECT" -> "Faire le lien avec ce que tu connais";
					case "INCONNU" -> behavioural ? "Préparer une situation vécue" : "Notions à vérifier";
					default -> "À acquérir";
				};
			}
			boolean proven = "EXACT".equals(this.level) && this.added == null;
			Group group;
			if (this.added != null || (this.mandatory && !proven && !behavioural)) {
				group = Group.IMPERATIF;
			}
			else if (this.mandatory || this.importance >= 2) {
				group = Group.APPROFONDIR;
			}
			else {
				group = Group.COMPLEMENTAIRE;
			}
			String priority = group == Group.IMPERATIF ? "Élevée"
					: group == Group.APPROFONDIR && !proven ? "Élevée" : group == Group.APPROFONDIR ? "Moyenne" : "Faible";
			String importanceLabel = this.mandatory ? "Obligatoire" : this.importance >= 2 ? "Importante" : "Souhaitée";
			String expected = behavioural ? "Savoir-être attendu"
					: this.mandatory ? "Opérationnel dès l'arrivée" : "Bonnes notions";
			String description = this.added != null
					? (this.description == null ? this.added : this.description + ". " + this.added)
					: this.description;
			return new Prerequisite(this.key, this.name, description, group, importanceLabel, expected, candidate, gap,
					priority, resources(this.name, behavioural), done);
		}
	}

	/** Liens de recherche, jamais des contenus inventés : documentation officielle et exercices. */
	static List<Resource> resources(String name, boolean behavioural) {
		String q = URLEncoder.encode(name, StandardCharsets.UTF_8);
		if (behavioural) {
			return List.of(new Resource("Méthode STAR pour préparer un exemple",
					"https://www.google.com/search?q=" + URLEncoder.encode("méthode STAR entretien " + name, StandardCharsets.UTF_8)));
		}
		return List.of(
				new Resource("Documentation officielle",
						"https://www.google.com/search?q=" + q + "+documentation+officielle"),
				new Resource("Tutoriel et exercices", "https://www.google.com/search?q=" + q + "+tutoriel+exercices"));
	}
}
