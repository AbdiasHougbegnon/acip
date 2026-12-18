package dev.acip.applications;

import java.util.UUID;

import dev.acip.applications.ApplicationService.Application;
import dev.acip.cv.render.CvPdfRenderer;
import dev.acip.cv.render.LetterLines;
import dev.acip.profile.application.ProfileDocumentService;
import dev.acip.profile.application.ProfileExceptions;
import tools.jackson.databind.JsonNode;

import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RestController;

/**
 * Documents figés d'une candidature approuvée, pour le worker qui la soumet (API interne, jeton du worker).
 * Rendus depuis la copie figée à l'approbation, jamais depuis la version courante du CV.
 */
@RestController
class InternalApplicationController {

	private final ApplicationService applications;

	private final CvPdfRenderer pdf;

	private final ProfileDocumentService documents;

	InternalApplicationController(ApplicationService applications, CvPdfRenderer pdf, ProfileDocumentService documents) {
		this.applications = applications;
		this.pdf = pdf;
		this.documents = documents;
	}

	@GetMapping("/internal/applications/{id}/cv.pdf")
	ResponseEntity<byte[]> cv(@PathVariable UUID id) {
		JsonNode cv = frozen(id).path("cv");
		byte[] photo = null;
		try {
			photo = this.documents.content(this.documents.activePhoto());
		}
		catch (ProfileExceptions.DocumentNotFound ex) {
			// pas de photo : CV sans photo
		}
		return pdf(this.pdf.render(cv, photo, "CV"));
	}

	@GetMapping("/internal/applications/{id}/letter.pdf")
	ResponseEntity<byte[]> letter(@PathVariable UUID id) {
		return pdf(this.pdf.render(LetterLines.of(frozen(id).path("letter")), null, "Lettre de motivation"));
	}

	private JsonNode frozen(UUID id) {
		Application app = this.applications.get(id);
		if (app.sentDocuments() == null) {
			throw new ApplicationService.ApplicationException("Candidature non approuvée : aucun document figé.");
		}
		return app.sentDocuments();
	}

	private static ResponseEntity<byte[]> pdf(byte[] body) {
		return ResponseEntity.ok().header(HttpHeaders.CONTENT_TYPE, "application/pdf").body(body);
	}
}
