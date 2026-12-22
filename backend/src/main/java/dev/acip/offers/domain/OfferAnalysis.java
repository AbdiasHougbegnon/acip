package dev.acip.offers.domain;

import java.util.List;

import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

/**
 * Analyse structurée d'une offre (contrat contracts/offer-analysis.v1.schema.json), produite par la Crew
 * « Job Intelligence ». Elle ne décrit que ce que dit l'offre : rien sur le candidat.
 */
public record OfferAnalysis(
		@Size(max = 300) String title,
		@Size(max = 200) String company,
		@Size(max = 200) String location,
		@Pattern(regexp = "STAGE|ALTERNANCE|CDD|CDI|FREELANCE|AUTRE") String contractType,
		@Size(max = 200) String rhythm,
		@Pattern(regexp = "^\\d{4}-(0[1-9]|1[0-2])$") String startDate,
		@Min(0) @Max(120) Integer durationMonths,
		@Pattern(regexp = "PRESENTIEL|HYBRIDE|TELETRAVAIL") String remote,
		@Size(max = 200) String educationLevel,
		@Size(max = 1000) String profileSummary,
		@Size(max = 40) List<@Size(max = 500) String> missions,
		@Valid @Size(max = 80) List<Requirement> requirements,
		@Valid @Size(max = 120) List<Keyword> keywords,
		@Size(max = 20) List<@Size(max = 300) String> eliminatory,
		/** Vocabulaire propre à l'employeur (directions, sites, programmes) : jamais une compétence du candidat. */
		@Size(max = 40) List<@Size(max = 200) String> employerTerms) {

	public record Requirement(
			@NotBlank @Size(max = 500) String text,
			@Pattern(regexp = "TECHNIQUE|COMPORTEMENTALE|DIPLOME|LANGUE|EXPERIENCE|AUTRE") String category,
			boolean mandatory,
			@Min(1) @Max(3) int importance) {
	}

	/** Mot-clé ATS : poids de 1 à 10, calculé par le code (fréquence et position dans l'offre). */
	public record Keyword(@NotBlank @Size(max = 100) String term, @Min(1) @Max(10) int weight, boolean mandatory) {
	}
}
