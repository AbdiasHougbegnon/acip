package dev.acip.cv.render;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.ArrayList;
import java.util.List;

import org.apache.pdfbox.Loader;
import org.apache.pdfbox.pdmodel.PDDocument;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

import org.springframework.stereotype.Component;

/**
 * Ajuste le CV sur une page, de façon déterministe, avant les tests ATS : un CV d'alternant tient sur une page.
 * Les retraits vont du moins utile au plus utile pour l'offre et sont tous notés dans {@code fitted} (affichés à
 * l'utilisateur) : d'abord les projets au-delà de deux, puis les formations les plus anciennes au-delà de trois, puis
 * une réalisation par expérience en partant de la plus ancienne (jamais en dessous de deux), puis les projets.
 * Rien n'est inventé : on ne fait que retirer.
 */
@Component
public class CvFit {

	private final CvPdfRenderer pdf;

	public CvFit(CvPdfRenderer pdf) {
		this.pdf = pdf;
	}

	public JsonNode fit(JsonNode original, byte[] photo) {
		ObjectNode cv = (ObjectNode) original.deepCopy();
		List<String> notes = new ArrayList<>();
		for (int step = 0; step < 30 && pages(cv, photo) > 1; step++) {
			if (!trimOnce(cv, notes)) {
				break; // plus rien à retirer sans perdre l'essentiel : le test T7 le signalera
			}
		}
		ArrayNode fitted = cv.putArray("fitted");
		notes.forEach(fitted::add);
		return cv;
	}

	private boolean trimOnce(ObjectNode cv, List<String> notes) {
		ArrayNode projects = (ArrayNode) cv.withArray("projects");
		if (projects.size() > 2) {
			notes.add("Projet retiré pour tenir sur une page : " + projects.get(projects.size() - 1).path("name").asString(""));
			projects.remove(projects.size() - 1);
			return true;
		}
		ArrayNode education = (ArrayNode) cv.withArray("education");
		if (education.size() > 3) {
			JsonNode removed = education.remove(education.size() - 1); // triées de la plus récente à la plus ancienne
			notes.add("Formation la plus ancienne retirée : " + removed.path("degree").asString(removed.path("school").asString("")));
			return true;
		}
		ArrayNode experiences = (ArrayNode) cv.withArray("experiences");
		for (int i = experiences.size() - 1; i >= 0; i--) {
			ArrayNode bullets = (ArrayNode) ((ObjectNode) experiences.get(i)).withArray("bullets");
			if (bullets.size() > 2) {
				bullets.remove(bullets.size() - 1);
				notes.add("Une réalisation retirée : " + experiences.get(i).path("company").asString(""));
				return true;
			}
		}
		if (!projects.isEmpty()) {
			notes.add("Projet retiré pour tenir sur une page : " + projects.get(projects.size() - 1).path("name").asString(""));
			projects.remove(projects.size() - 1);
			return true;
		}
		return false;
	}

	private int pages(JsonNode cv, byte[] photo) {
		try (PDDocument doc = Loader.loadPDF(this.pdf.render(cv, photo, "CV"))) {
			return doc.getNumberOfPages();
		}
		catch (IOException ex) {
			throw new UncheckedIOException(ex);
		}
	}
}
