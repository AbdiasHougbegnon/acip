package dev.acip.cv.render;

import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

import dev.acip.cv.render.CvLines.Kind;
import dev.acip.cv.render.CvLines.Line;
import tools.jackson.databind.JsonNode;

import static dev.acip.cv.render.CvLines.join;
import static dev.acip.cv.render.CvLines.s;

/**
 * Lettre de motivation en lignes, pour les mêmes moteurs de rendu que le CV : en-tête du candidat, destinataire,
 * lieu et date, objet, formule d'appel, paragraphes écrits par l'agent, formule de politesse, signature. Tout est
 * dans le corps du document ; aucun tiret long.
 */
public final class LetterLines {

	private static final DateTimeFormatter DATE = DateTimeFormatter.ofPattern("d MMMM yyyy", Locale.FRENCH);

	private LetterLines() {
	}

	public static List<Line> of(JsonNode letter) {
		List<Line> lines = new ArrayList<>();
		JsonNode h = letter.path("header");
		lines.add(new Line(Kind.NAME, join(" ", s(h, "firstName"), s(h, "lastName"))));
		lines.add(new Line(Kind.CONTACT, s(h, "address")));
		lines.add(new Line(Kind.CONTACT, join(" ", s(h, "postalCode"), s(h, "city"))));
		lines.add(new Line(Kind.CONTACT, join(" · ", s(h, "email"), s(h, "phone"))));
		if (letter.path("lab").asBoolean(false)) {
			lines.add(new Line(Kind.CONTACT, "SIMULATION : profil entièrement fictif, document de test, ne pas envoyer"));
		}
		JsonNode to = letter.path("recipient");
		lines.add(new Line(Kind.ITEM_TITLE, s(to, "company")));
		lines.add(new Line(Kind.CONTACT, s(to, "location")));
		String date = s(letter, "date");
		String when = date == null ? null : LocalDate.parse(date).format(DATE);
		lines.add(new Line(Kind.TEXT, join(", le ", s(h, "city"), when)));
		lines.add(new Line(Kind.ITEM_TITLE, "Objet : " + s(letter, "subject")));
		lines.add(new Line(Kind.PARAGRAPH, s(letter, "salutation")));
		letter.path("paragraphs").forEach(p -> lines.add(new Line(Kind.PARAGRAPH, p.asString(""))));
		lines.add(new Line(Kind.PARAGRAPH, s(letter, "closing")));
		lines.add(new Line(Kind.PARAGRAPH, s(letter, "signature")));
		return lines.stream()
			.filter(l -> l.text() != null && !l.text().isBlank() && !l.text().equals("Objet : null"))
			.map(l -> new Line(l.kind(), CvLines.withoutLongDashes(l.text())))
			.toList();
	}
}
