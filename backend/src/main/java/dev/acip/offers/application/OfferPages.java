package dev.acip.offers.application;

import java.net.URI;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;

import org.jsoup.Jsoup;
import org.jsoup.nodes.Document;
import org.jsoup.nodes.Element;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Règles et lecture d'une page d'offre, sans aucun accès réseau (testables seules) : sites refusés, robots.txt,
 * extraction du texte (données schema.org JobPosting d'abord, puis contenu principal de la page).
 */
public final class OfferPages {

	/** Sites dont les conditions d'utilisation interdisent la lecture automatisée : l'utilisateur colle le texte. */
	private static final Set<String> FORBIDDEN_SITES = Set.of("linkedin.com", "indeed.com", "indeed.fr", "glassdoor.com",
			"glassdoor.fr");

	static final int MIN_TEXT_CHARS = 150;

	private OfferPages() {
	}

	/** Le site fait-il partie de ceux dont les conditions interdisent la lecture par script (LinkedIn, Indeed, Glassdoor) ? */
	public static boolean isRestrictedHost(String host) {
		String h = host == null ? "" : host.toLowerCase(Locale.ROOT);
		return FORBIDDEN_SITES.stream().anyMatch(site -> h.equals(site) || h.endsWith("." + site));
	}

	/** Vérifie la forme de l'URL et le site. Lève InvalidOfferException avec un message pour l'utilisateur. */
	public static URI checkUrl(String raw) {
		return checkUrl(raw, false);
	}

	/**
	 * Comme {@link #checkUrl(String)} ; {@code allowRestricted} (réglage {@code ACIP_ALLOW_RESTRICTED_SITES}) lève le
	 * refus de LinkedIn, Indeed et Glassdoor. Les protections du site (CAPTCHA, connexion) ne sont jamais contournées.
	 */
	public static URI checkUrl(String raw, boolean allowRestricted) {
		URI uri;
		try {
			uri = URI.create(raw.strip());
		}
		catch (IllegalArgumentException ex) {
			throw new InvalidOfferException("Adresse invalide.");
		}
		String scheme = uri.getScheme() == null ? "" : uri.getScheme().toLowerCase(Locale.ROOT);
		if (!scheme.equals("http") && !scheme.equals("https") || uri.getHost() == null) {
			throw new InvalidOfferException("Seules les adresses http ou https sont acceptées.");
		}
		if (uri.getUserInfo() != null) {
			throw new InvalidOfferException("Adresse refusée : identifiants dans l'URL.");
		}
		String host = uri.getHost().toLowerCase(Locale.ROOT);
		for (String site : FORBIDDEN_SITES) {
			if (!allowRestricted && (host.equals(site) || host.endsWith("." + site))) {
				throw new InvalidOfferException(("Les conditions d'utilisation de %s interdisent la lecture automatique "
						+ "de ses pages : copie le texte de l'offre et colle-le.").formatted(site));
			}
		}
		return uri;
	}

	/**
	 * Règles robots.txt qui s'appliquent à ACIP (groupe « acip » s'il existe, sinon « * »). Renvoie true si le chemin
	 * est autorisé. La règle la plus longue l'emporte ; à longueur égale, Allow l'emporte.
	 */
	public static boolean robotsAllows(String robotsTxt, String path) {
		if (robotsTxt == null || robotsTxt.isBlank()) {
			return true;
		}
		List<String[]> star = new ArrayList<>();
		List<String[]> ours = new ArrayList<>();
		List<String> agents = new ArrayList<>();
		boolean inRules = false;
		List<List<String[]>> targets = new ArrayList<>();
		for (String rawLine : robotsTxt.split("\\R")) {
			String line = rawLine.replaceAll("#.*", "").strip();
			int colon = line.indexOf(':');
			if (colon < 0) {
				continue;
			}
			String key = line.substring(0, colon).strip().toLowerCase(Locale.ROOT);
			String value = line.substring(colon + 1).strip();
			if (key.equals("user-agent")) {
				if (inRules) {
					agents.clear();
					inRules = false;
				}
				agents.add(value.toLowerCase(Locale.ROOT));
				targets = new ArrayList<>();
				if (agents.contains("*")) {
					targets.add(star);
				}
				if (agents.stream().anyMatch(a -> a.startsWith("acip"))) {
					targets.add(ours);
				}
			}
			else if (key.equals("allow") || key.equals("disallow")) {
				inRules = true;
				for (List<String[]> target : targets) {
					target.add(new String[] { key, value });
				}
			}
		}
		List<String[]> rules = ours.isEmpty() ? star : ours;
		String best = null;
		int bestLength = -1;
		for (String[] rule : rules) {
			String pattern = rule[1];
			if (pattern.isEmpty()) {
				continue;
			}
			if (matches(pattern, path) && (pattern.length() > bestLength
					|| pattern.length() == bestLength && rule[0].equals("allow"))) {
				best = rule[0];
				bestLength = pattern.length();
			}
		}
		return best == null || best.equals("allow");
	}

	private static boolean matches(String pattern, String path) {
		boolean anchored = pattern.endsWith("$");
		String body = anchored ? pattern.substring(0, pattern.length() - 1) : pattern;
		String regex = java.util.regex.Pattern.quote(body).replace("*", "\\E.*\\Q");
		return path.matches(regex + (anchored ? "" : ".*"));
	}

	/** Texte de l'offre : JobPosting (JSON-LD) s'il existe, sinon le contenu principal de la page. */
	public static String extractText(String html, String baseUri, JsonMapper json) {
		Document page = Jsoup.parse(html, baseUri);
		String fromJsonLd = jobPostingText(page, json);
		if (fromJsonLd != null && fromJsonLd.length() >= MIN_TEXT_CHARS) {
			return fromJsonLd;
		}
		page.select("script, style, noscript, nav, footer, header, form, iframe, svg, button, aside").remove();
		Element main = page.selectFirst("main, article, [role=main]");
		Element root = main != null ? main : page.body();
		String title = page.title();
		String text = root == null ? "" : root.wholeText();
		return (title == null || title.isBlank() ? "" : title + "\n\n") + text;
	}

	/** « Vous allez être redirigé vers l'offre » : une page de passage, courte, sans annonce. */
	static boolean isRedirectPage(String text) {
		return text.length() < 1_500 && text.matches("(?isu).*\\bvous allez [êe]tre redirig[ée].*");
	}

	/** La page contient-elle les données d'une annonce (schema.org JobPosting) ? */
	static boolean hasJobPosting(String html, JsonMapper json) {
		return jobPostingText(Jsoup.parse(html), json) != null;
	}

	private static String jobPostingText(Document page, JsonMapper json) {
		for (Element script : page.select("script[type=application/ld+json]")) {
			try {
				JsonNode node = findJobPosting(json.readTree(script.data()));
				if (node != null) {
					StringBuilder text = new StringBuilder();
					append(text, node.path("title").asString(""));
					append(text, node.path("hiringOrganization").path("name").asString(""));
					JsonNode address = node.path("jobLocation").isArray() ? node.path("jobLocation").path(0)
							: node.path("jobLocation");
					append(text, address.path("address").path("addressLocality").asString(""));
					append(text, node.path("employmentType").isArray() ? node.path("employmentType").toString()
							: node.path("employmentType").asString(""));
					append(text, Jsoup.parse(node.path("description").asString("")).wholeText());
					return text.toString().strip();
				}
			}
			catch (RuntimeException ex) {
				// JSON-LD mal formé : on passe au contenu de la page.
			}
		}
		return null;
	}

	private static JsonNode findJobPosting(JsonNode node) {
		if (node == null) {
			return null;
		}
		if (node.isArray()) {
			for (JsonNode child : node) {
				JsonNode found = findJobPosting(child);
				if (found != null) {
					return found;
				}
			}
			return null;
		}
		if (node.has("@graph")) {
			return findJobPosting(node.get("@graph"));
		}
		JsonNode type = node.path("@type");
		boolean isJob = type.isArray() ? type.toString().contains("JobPosting") : "JobPosting".equals(type.asString(""));
		return isJob ? node : null;
	}

	private static void append(StringBuilder text, String value) {
		if (value != null && !value.isBlank()) {
			text.append(value.strip()).append("\n\n");
		}
	}
}
