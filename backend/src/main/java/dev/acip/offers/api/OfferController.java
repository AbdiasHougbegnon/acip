package dev.acip.offers.api;

import java.io.IOException;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

import dev.acip.cv.application.CvService;
import dev.acip.offers.application.InvalidOfferException;
import dev.acip.offers.application.OfferMatchService;
import dev.acip.offers.application.OfferMatchService.Match;
import dev.acip.offers.application.OfferService;
import dev.acip.offers.application.OfferService.Imported;
import dev.acip.offers.domain.ContractKind;
import dev.acip.offers.domain.JobOffer;
import dev.acip.offers.domain.OfferAnalysis;
import jakarta.validation.constraints.Size;

import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

/** Offres : import (texte collé, page web, fichier), liste, détail avec analyse, nouvelle analyse, suppression. */
@RestController
@RequestMapping("/api/v1/offers")
class OfferController {

	private final OfferService offers;

	private final OfferMatchService matches;

	private final CvService cvs;

	OfferController(OfferService offers, OfferMatchService matches, CvService cvs) {
		this.offers = offers;
		this.matches = matches;
		this.cvs = cvs;
	}

	record OfferSummary(UUID id, JobOffer.Source source, String url, String title, String company, String location,
			JobOffer.Status status, String analysisError, Instant createdAt, String matchStatus, Integer fit,
			String priority, ContractKind contract) {

		static OfferSummary of(JobOffer o) {
			return of(o, null);
		}

		static OfferSummary of(JobOffer o, Match m) {
			return new OfferSummary(o.id(), o.source(), o.url(), o.title() != null ? o.title() : provisionalTitle(o.rawText()), o.company(), o.location(), o.status(),
					o.analysisError(), o.createdAt(), m == null ? null : m.status(), m == null ? null : m.fit(),
					m == null ? null : m.priority(), ContractKind.of(o));
		}
	}

	/** Avant l'analyse, la première ligne de l'annonce : c'est l'intitulé du poste sur presque tous les sites. */
	static String provisionalTitle(String text) {
		String first = text == null ? "" : text.lines().map(String::strip).filter(l -> !l.isEmpty()).findFirst().orElse("")
			.replaceFirst("(?i)^offre\\s+(?:d')?emploi\\s+(?:(?:cdi|cdd|stage|alternance|int[ée]rim)\\s+)?", "")
			.replaceFirst("(?i)\\s+-\\s+recrutement par\\b.*$", "");
		return first.isEmpty() ? null : first.length() <= 120 ? first : first.substring(0, 119).strip() + "…";
	}

	record OfferDetail(OfferSummary offer, String originalFilename, String text, OfferAnalysis analysis, Match match) {
	}

	record ImportRequest(@Size(max = 60_000) String text, @Size(max = 2_000) String url) {
	}

	@PostMapping(consumes = MediaType.APPLICATION_JSON_VALUE)
	ResponseEntity<OfferSummary> importOffer(@RequestBody ImportRequest request) {
		boolean hasUrl = request.url() != null && !request.url().isBlank();
		boolean hasText = request.text() != null && !request.text().isBlank();
		if (hasUrl == hasText) {
			throw new InvalidOfferException("Donne soit le texte de l'offre, soit son adresse.");
		}
		return respond(hasUrl ? this.offers.fromUrl(request.url()) : this.offers.fromText(request.text()));
	}

	@PostMapping(path = "/file", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
	ResponseEntity<OfferSummary> importFile(@RequestParam("file") MultipartFile file) throws IOException {
		return respond(this.offers.fromFile(file.getOriginalFilename(), file.getBytes()));
	}

	@GetMapping
	List<OfferSummary> list() {
		return this.offers.list()
			.stream()
			.map(o -> OfferSummary.of(o, this.matches.forOffer(o).orElse(null)))
			.toList();
	}

	@GetMapping("/{id}")
	OfferDetail detail(@PathVariable UUID id) {
		JobOffer offer = this.offers.get(id);
		Match match = this.matches.forOffer(offer).orElse(null);
		return new OfferDetail(OfferSummary.of(offer, match), offer.originalFilename(), offer.rawText(),
				this.offers.analysis(offer), match);
	}

	@PostMapping("/{id}/reanalyze")
	OfferSummary reanalyze(@PathVariable UUID id) {
		return OfferSummary.of(this.offers.reanalyze(id));
	}

	@DeleteMapping("/{id}")
	ResponseEntity<Void> delete(@PathVariable UUID id) {
		this.matches.scrub(id);
		this.cvs.scrubForOffer(id);
		this.offers.delete(id);
		return ResponseEntity.noContent().build();
	}

	/** 201 pour une nouvelle offre, 200 si elle était déjà importée (même texte). */
	private static ResponseEntity<OfferSummary> respond(Imported imported) {
		return ResponseEntity.status(imported.created() ? HttpStatus.CREATED : HttpStatus.OK)
			.body(OfferSummary.of(imported.offer()));
	}
}
