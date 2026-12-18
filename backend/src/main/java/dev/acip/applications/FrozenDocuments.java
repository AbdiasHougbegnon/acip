package dev.acip.applications;

import java.util.Locale;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import dev.acip.cv.render.CvPdfRenderer;
import dev.acip.cv.render.LetterLines;
import dev.acip.profile.application.ProfileDocumentService;
import dev.acip.profile.application.ProfileExceptions;
import tools.jackson.databind.JsonNode;

import org.springframework.stereotype.Component;

/** PDF du CV et de la lettre rendus depuis la copie figée à l'approbation, jamais depuis la version courante. */
@Component
public class FrozenDocuments {

	private static final Pattern EMAIL = Pattern.compile("[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\\.[A-Za-z]{2,}");

	private static final Pattern APPLY_CONTEXT = Pattern.compile(
			"(candidature|cv|postuler|envoy|adress|transmet|apply|send|contact)", Pattern.CASE_INSENSITIVE);

	private final CvPdfRenderer pdf;

	private final ProfileDocumentService documents;

	FrozenDocuments(CvPdfRenderer pdf, ProfileDocumentService documents) {
		this.pdf = pdf;
		this.documents = documents;
	}

	public byte[] cvPdf(JsonNode frozen) {
		byte[] photo = null;
		try {
			photo = this.documents.content(this.documents.activePhoto());
		}
		catch (ProfileExceptions.DocumentNotFound ex) {
			// pas de photo : CV sans photo
		}
		return this.pdf.render(frozen.path("cv"), photo, "CV");
	}

	public byte[] letterPdf(JsonNode frozen) {
		return this.pdf.render(LetterLines.of(frozen.path("letter")), null, "Lettre de motivation");
	}

	/**
	 * Adresse de candidature citée par l'offre (« envoyez votre CV à … ») : la première adresse précédée, dans les
	 * 80 caractères, d'un mot de candidature. Les adresses de type « ne pas répondre » sont ignorées.
	 */
	public static Optional<String> applyEmail(String offerText) {
		if (offerText == null) {
			return Optional.empty();
		}
		Matcher m = EMAIL.matcher(offerText);
		while (m.find()) {
			String email = m.group().toLowerCase(Locale.ROOT);
			String before = offerText.substring(Math.max(0, m.start() - 80), m.start());
			if (!email.contains("noreply") && !email.contains("no-reply") && APPLY_CONTEXT.matcher(before).find()) {
				return Optional.of(email);
			}
		}
		return Optional.empty();
	}
}
