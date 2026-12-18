package dev.acip.cv.render;

import java.util.ArrayList;
import java.util.List;

import dev.acip.cv.render.CvLines.Kind;
import dev.acip.cv.render.CvLines.Line;
import tools.jackson.databind.JsonNode;

/**
 * Rapport ATS téléchargeable : résultat des 10 tests du meilleur cycle, détail des échecs, historique des cycles,
 * ajouts à confirmer et contrôles des faits. Tout vient des résultats enregistrés : rien n'est recalculé ni inventé.
 */
public final class ReportLines {

	private ReportLines() {
	}

	public record CycleSummary(int cycle, JsonNode report) {
	}

	public static List<Line> of(String offerLabel, int version, JsonNode cv, JsonNode report, List<CycleSummary> cycles,
			Integer bestCycle) {
		List<Line> lines = new ArrayList<>();
		lines.add(new Line(Kind.NAME, "Rapport ATS"));
		lines.add(new Line(Kind.TITLE, offerLabel + " | CV v" + version));
		if (report != null && report.isObject()) {
			lines.add(new Line(Kind.CONTACT, "Tests réussis : " + report.path("passed").asInt() + "/"
					+ report.path("applicable").asInt() + " · score moyen " + report.path("score").asString("?")
					+ " · seuil " + report.path("threshold").asInt(75)
					+ (bestCycle == null ? "" : " · meilleur cycle " + bestCycle)));
			lines.add(new Line(Kind.SECTION, "Les 10 tests"));
			for (JsonNode t : report.path("tests")) {
				String verdict = !t.path("applicable").asBoolean(true) ? "non applicable"
						: t.path("passed").asBoolean(false) ? "réussi" : "échoué";
				lines.add(new Line(Kind.ITEM_TITLE, t.path("id").asString("") + " " + t.path("name").asString("") + " : "
						+ verdict + (t.path("applicable").asBoolean(true) ? " (" + t.path("score").asInt() + "/100)" : "")));
				lines.add(new Line(Kind.TEXT, t.path("details").asString("")));
				for (JsonNode f : t.path("failures")) {
					List<String> terms = new ArrayList<>();
					f.path("terms").forEach(x -> terms.add(x.asString("")));
					lines.add(new Line(Kind.BULLET, (f.path("correctable").asBoolean(false) ? "À corriger : " : "Non corrigeable : ")
							+ f.path("reason").asString("") + (terms.isEmpty() ? "" : " (" + String.join(", ", terms) + ")")
							+ ". " + f.path("hint").asString("")));
				}
			}
		}
		if (!cycles.isEmpty()) {
			lines.add(new Line(Kind.SECTION, "Historique des cycles"));
			for (CycleSummary c : cycles) {
				JsonNode r = c.report();
				lines.add(new Line(Kind.BULLET, "Cycle " + c.cycle() + (c.cycle() == 0 ? " (génération)" : " (optimisation)")
						+ " : " + (r == null ? "non évalué" : r.path("passed").asInt() + "/" + r.path("applicable").asInt()
								+ ", score " + r.path("score").asString("?"))));
			}
		}
		if (cv != null && !cv.path("added").isEmpty()) {
			lines.add(new Line(Kind.SECTION, "Ajouté au CV, à confirmer"));
			cv.path("added").forEach(a -> lines.add(new Line(Kind.BULLET, a.path("text").asString("") + " (" + a.path("where").asString("") + ")")));
		}
		if (cv != null && !cv.path("checks").isEmpty()) {
			lines.add(new Line(Kind.SECTION, "Contrôles des faits"));
			cv.path("checks").forEach(k -> lines.add(new Line(Kind.BULLET, k.path("level").asString("") + " : "
					+ k.path("message").asString(""))));
		}
		if (cv != null && !cv.path("fitted").isEmpty()) {
			lines.add(new Line(Kind.SECTION, "Ajustement sur une page"));
			cv.path("fitted").forEach(n -> lines.add(new Line(Kind.BULLET, n.asString(""))));
		}
		if (report != null) {
			lines.add(new Line(Kind.TEXT, report.path("disclaimer").asString("")));
		}
		return lines.stream()
			.filter(l -> l.text() != null && !l.text().isBlank())
			.map(l -> new Line(l.kind(), CvLines.withoutLongDashes(l.text())))
			.toList();
	}
}
