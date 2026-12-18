package dev.acip.cv.api;

import java.nio.charset.StandardCharsets;
import java.text.Normalizer;
import java.util.List;
import java.util.UUID;

import dev.acip.cv.application.CvService;
import dev.acip.cv.application.CvService.CvVersion;
import dev.acip.cv.render.CvDocxRenderer;
import dev.acip.cv.render.CvPdfRenderer;
import dev.acip.cv.render.LetterLines;
import dev.acip.cv.render.ReportLines;
import dev.acip.offers.application.OfferService;
import dev.acip.profile.application.ProfileDocumentService;
import dev.acip.profile.application.ProfileExceptions;
import dev.acip.profile.domain.ProfileDocument;

import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** CV par offre : génération d'une nouvelle version, versions, contenu, PDF et DOCX avec ou sans photo. */
@RestController
class CvController {

	private final CvService cvs;

	private final OfferService offers;

	private final ProfileDocumentService documents;

	private final CvPdfRenderer pdf;

	private final CvDocxRenderer docx;

	CvController(CvService cvs, OfferService offers, ProfileDocumentService documents, CvPdfRenderer pdf,
			CvDocxRenderer docx) {
		this.cvs = cvs;
		this.offers = offers;
		this.documents = documents;
		this.pdf = pdf;
		this.docx = docx;
	}

	@PostMapping("/api/v1/offers/{offerId}/cv")
	ResponseEntity<CvVersion> generate(@PathVariable UUID offerId, @RequestParam(defaultValue = "false") boolean lab) {
		return ResponseEntity.status(HttpStatus.CREATED).body(this.cvs.generate(offerId, lab));
	}

	@GetMapping("/api/v1/offers/{offerId}/cv")
	List<CvVersion> versions(@PathVariable UUID offerId) {
		return this.cvs.list(offerId);
	}

	@GetMapping("/api/v1/cv/{id}")
	CvVersion get(@PathVariable UUID id) {
		return this.cvs.get(id);
	}

	@GetMapping("/api/v1/cv/{id}/cycles")
	List<CvService.Cycle> cycles(@PathVariable UUID id) {
		return this.cvs.cycles(id);
	}

	@GetMapping("/api/v1/cv/{id}/pdf")
	ResponseEntity<byte[]> pdf(@PathVariable UUID id, @RequestParam(defaultValue = "true") boolean photo,
			@RequestParam(defaultValue = "false") boolean download) {
		CvVersion cv = ready(id);
		Photo picture = photo ? photo() : null;
		byte[] body = this.pdf.render(cv.cv(), picture == null ? null : picture.bytes(), title(cv));
		return file(body, "application/pdf", filename(cv, "CV", photo, "pdf"), download);
	}

	@GetMapping("/api/v1/cv/{id}/docx")
	ResponseEntity<byte[]> docx(@PathVariable UUID id, @RequestParam(defaultValue = "true") boolean photo) {
		CvVersion cv = ready(id);
		Photo picture = photo ? photo() : null;
		byte[] body = this.docx.render(cv.cv(), picture == null ? null : picture.bytes(),
				picture != null && picture.png(), title(cv));
		return file(body, "application/vnd.openxmlformats-officedocument.wordprocessingml.document",
				filename(cv, "CV", photo, "docx"), true);
	}

	@GetMapping("/api/v1/cv/{id}/letter/pdf")
	ResponseEntity<byte[]> letterPdf(@PathVariable UUID id, @RequestParam(defaultValue = "false") boolean download) {
		CvVersion cv = withLetter(id);
		byte[] body = this.pdf.render(LetterLines.of(cv.cv().path("letter")), null, letterTitle(cv));
		return file(body, "application/pdf", filename(cv, "LM", true, "pdf"), download);
	}

	@GetMapping("/api/v1/cv/{id}/letter/docx")
	ResponseEntity<byte[]> letterDocx(@PathVariable UUID id) {
		CvVersion cv = withLetter(id);
		byte[] body = this.docx.render(LetterLines.of(cv.cv().path("letter")), null, false, letterTitle(cv));
		return file(body, "application/vnd.openxmlformats-officedocument.wordprocessingml.document",
				filename(cv, "LM", true, "docx"), true);
	}

	@GetMapping("/api/v1/cv/{id}/report/pdf")
	ResponseEntity<byte[]> report(@PathVariable UUID id) {
		CvVersion cv = this.cvs.get(id);
		if (cv.report() == null) {
			throw new CvService.CvException("Les tests ATS de cette version ne sont pas terminés.");
		}
		var offer = this.offers.get(cv.offerId());
		String label = String.join(" | ", java.util.stream.Stream.of(offer.title(), offer.company())
			.filter(x -> x != null && !x.isBlank())
			.toList());
		var cycles = this.cvs.cycles(id).stream().map(c -> new ReportLines.CycleSummary(c.cycle(), c.report())).toList();
		byte[] body = this.pdf.render(ReportLines.of(label.isBlank() ? "Offre" : label, cv.version(), cv.cv(),
				cv.report(), cycles, cv.bestCycle()), null, "Rapport ATS");
		return file(body, "application/pdf", filename(cv, "Rapport-ATS", true, "pdf"), true);
	}

	private CvVersion withLetter(UUID id) {
		CvVersion cv = ready(id);
		if (!cv.cv().path("letter").isObject()) {
			throw new CvService.CvException("Cette version n'a pas de lettre de motivation.");
		}
		return cv;
	}

	private String letterTitle(CvVersion cv) {
		return title(cv).replaceFirst("^CV", "Lettre de motivation");
	}

	private CvVersion ready(UUID id) {
		CvVersion cv = this.cvs.get(id);
		if (cv.cv() == null) {
			throw new CvService.CvException("Ce CV n'est pas encore généré.");
		}
		return cv;
	}

	private record Photo(byte[] bytes, boolean png) {
	}

	private Photo photo() {
		try {
			ProfileDocument active = this.documents.activePhoto();
			return new Photo(this.documents.content(active), active.mediaType().contains("png"));
		}
		catch (ProfileExceptions.DocumentNotFound ex) {
			return null;
		}
	}

	private String title(CvVersion cv) {
		var h = cv.cv().path("header");
		return ("CV " + h.path("firstName").asString("") + " " + h.path("lastName").asString("")).strip();
	}

	private String filename(CvVersion cv, String kind, boolean photo, String extension) {
		var h = cv.cv().path("header");
		String company = this.offers.get(cv.offerId()).company();
		String raw = (cv.lab() ? "SIMULATION_" : "") + String.join("_", kind, h.path("firstName").asString(""), h.path("lastName").asString(""),
				company == null ? "" : company, "v" + cv.version()) + (photo ? "" : "_sans-photo");
		String ascii = Normalizer.normalize(raw, Normalizer.Form.NFKD).replaceAll("\\p{M}", "")
			.replaceAll("[^A-Za-z0-9_-]+", "-")
			.replaceAll("-{2,}", "-");
		return ascii + "." + extension;
	}

	private static ResponseEntity<byte[]> file(byte[] body, String type, String filename, boolean download) {
		ContentDisposition disposition = (download ? ContentDisposition.attachment() : ContentDisposition.inline())
			.filename(filename, StandardCharsets.UTF_8)
			.build();
		return ResponseEntity.ok()
			.header(HttpHeaders.CONTENT_TYPE, type)
			.header(HttpHeaders.CONTENT_DISPOSITION, disposition.toString())
			.header(HttpHeaders.CACHE_CONTROL, "no-store")
			.header("X-Content-Type-Options", "nosniff")
			.body(body);
	}
}
