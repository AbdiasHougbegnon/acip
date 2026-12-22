package dev.acip.cv.render;

import java.util.ArrayList;
import java.util.List;

import tools.jackson.databind.JsonNode;

/**
 * Contenu du CV mis en lignes logiques, commun au PDF et au DOCX : même ordre, mêmes titres de section standard
 * (lus par les ATS), une seule colonne, aucun tableau ni texte dans les en-têtes et pieds de page.
 */
public final class CvLines {

	public enum Kind {
		NAME, TITLE, CONTACT, SECTION, ITEM_TITLE, ITEM_META, BULLET, TEXT, PARAGRAPH
	}

	public record Line(Kind kind, String text) {
	}

	private CvLines() {
	}

	public static List<Line> of(JsonNode cv) {
		List<Line> lines = new ArrayList<>();
		JsonNode h = cv.path("header");
		lines.add(new Line(Kind.NAME, join(" ", s(h, "firstName"), s(h, "lastName"))));
		lines.add(new Line(Kind.TITLE, s(cv, "title")));
		if (cv.path("lab").asBoolean(false)) {
			lines.add(new Line(Kind.CONTACT, "SIMULATION : profil entièrement fictif, document de test, ne pas envoyer"));
		}
		lines.add(new Line(Kind.CONTACT, join(" · ", s(h, "email"), s(h, "phone"),
				join(" ", s(h, "postalCode"), s(h, "city")), s(h, "linkedin"), s(h, "github"), s(h, "portfolio"))));
		JsonNode alt = cv.path("alternance");
		String rhythm = join(" · ", s(alt, "rhythm") == null ? null : "Rythme : " + s(alt, "rhythm"),
				s(alt, "startDate") == null ? null : "Disponible à partir de " + month(s(alt, "startDate")),
				alt.path("durationMonths").isNumber() ? alt.path("durationMonths").asInt() + " mois" : null);
		if (rhythm != null) {
			// Un CV généré avant l'ajout de contractType était toujours présenté comme une alternance.
			String contract = cv.has("contractType") ? contract(s(cv, "contractType")) : "Alternance";
			boolean named = "Alternance".equals(contract) || "Stage".equals(contract);
			lines.add(new Line(Kind.CONTACT, named ? contract + " : " + rhythm : rhythm));
		}
		if (s(cv, "summary") != null) {
			lines.add(new Line(Kind.SECTION, "Profil"));
			lines.add(new Line(Kind.TEXT, s(cv, "summary")));
		}
		if (!cv.path("experiences").isEmpty()) {
			lines.add(new Line(Kind.SECTION, "Expérience professionnelle"));
			for (JsonNode e : cv.path("experiences")) {
				lines.add(new Line(Kind.ITEM_TITLE, join(" | ", s(e, "title"), s(e, "company"))));
				lines.add(new Line(Kind.ITEM_META, join(" · ", period(s(e, "startDate"), s(e, "endDate"), false),
						contract(s(e, "contractType")), s(e, "location"))));
				e.path("bullets").forEach(b -> lines.add(new Line(Kind.BULLET, b.asString(""))));
			}
		}
		if (!cv.path("projects").isEmpty()) {
			lines.add(new Line(Kind.SECTION, "Projets"));
			for (JsonNode p : cv.path("projects")) {
				lines.add(new Line(Kind.ITEM_TITLE, join(" | ", s(p, "name"), s(p, "url"))));
				p.path("bullets").forEach(b -> lines.add(new Line(Kind.BULLET, b.asString(""))));
			}
		}
		if (!cv.path("education").isEmpty()) {
			lines.add(new Line(Kind.SECTION, "Formation"));
			for (JsonNode e : cv.path("education")) {
				String degree = s(e, "degree") != null ? s(e, "degree") : s(e, "program");
				lines.add(new Line(Kind.ITEM_TITLE, join(" | ", join(" ", degree,
						s(e, "degreeLevel") == null ? null : "(" + s(e, "degreeLevel") + ")"), s(e, "school"))));
				lines.add(new Line(Kind.ITEM_META, join(" · ", period(s(e, "startDate"), s(e, "endDate"),
						e.path("current").asBoolean(false)), s(e, "specialty"))));
			}
		}
		if (!cv.path("certifications").isEmpty()) {
			lines.add(new Line(Kind.SECTION, "Certifications"));
			for (JsonNode c : cv.path("certifications")) {
				lines.add(new Line(Kind.BULLET, join(" | ", s(c, "name"), s(c, "issuer"),
						s(c, "date") == null ? null : month(s(c, "date")))));
			}
		}
		if (!cv.path("skills").isEmpty()) {
			lines.add(new Line(Kind.SECTION, "Compétences"));
			for (JsonNode g : cv.path("skills")) {
				List<String> items = new ArrayList<>();
				g.path("items").forEach(i -> items.add(i.asString("")));
				lines.add(new Line(Kind.TEXT, s(g, "category") + " : " + String.join(", ", items)));
			}
		}
		if (!cv.path("languages").isEmpty()) {
			lines.add(new Line(Kind.SECTION, "Langues"));
			List<String> langs = new ArrayList<>();
			cv.path("languages").forEach(l -> langs.add(join(" ", s(l, "name"),
					s(l, "level") == null ? null : "(" + s(l, "level") + ")")));
			lines.add(new Line(Kind.TEXT, String.join(" · ", langs)));
		}
		return lines.stream()
			.filter(l -> l.text() != null && !l.text().isBlank())
			.map(l -> new Line(l.kind(), withoutLongDashes(l.text())))
			.toList();
	}

	/**
	 * Aucun tiret long ni demi-cadratin dans le CV (choix de l'utilisateur, 17/12/2026), quelle que soit l'origine du
	 * texte : profil, agents ou gabarit. Entre deux mots il devient une virgule, ailleurs un trait d'union.
	 */
	public static String withoutLongDashes(String text) {
		return text.replaceAll("\\s*[\u2014\u2013]\\s+", ", ").replaceAll("[\u2014\u2013]", "-");
	}

	static String month(String yyyyMm) {
		return yyyyMm == null || yyyyMm.length() != 7 ? yyyyMm : yyyyMm.substring(5) + "/" + yyyyMm.substring(0, 4);
	}

	static String period(String start, String end, boolean current) {
		if (start == null && end == null) {
			return null;
		}
		if (end == null || current) {
			return start == null ? month(end) : "Depuis " + month(start);
		}
		return (start == null ? "" : month(start) + " à ") + month(end);
	}

	private static String contract(String type) {
		return type == null ? null : switch (type) {
			case "STAGE" -> "Stage";
			case "ALTERNANCE" -> "Alternance";
			case "FREELANCE" -> "Freelance";
			case "CDI", "CDD" -> type;
			default -> null;
		};
	}

	static String s(JsonNode node, String field) {
		JsonNode value = node.path(field);
		String text = value.isMissingNode() || value.isNull() ? null : value.asString("").strip();
		return text == null || text.isEmpty() ? null : text;
	}

	static String join(String separator, String... parts) {
		List<String> kept = new ArrayList<>();
		for (String part : parts) {
			if (part != null && !part.isBlank()) {
				kept.add(part.strip());
			}
		}
		return kept.isEmpty() ? null : String.join(separator, kept);
	}
}
