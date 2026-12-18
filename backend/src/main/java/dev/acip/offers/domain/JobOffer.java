package dev.acip.offers.domain;

import java.time.Instant;
import java.util.UUID;

/** Une offre importée. analysisJson est le JSON validé de {@link OfferAnalysis}, ou null. */
public record JobOffer(
		UUID id,
		Source source,
		String url,
		String originalFilename,
		String rawText,
		String title,
		String company,
		String location,
		Status status,
		String analysisJson,
		UUID analysisTaskId,
		String analysisError,
		Instant createdAt) {

	public enum Source {
		TEXT, FILE, URL, CONNECTOR, EMAIL
	}

	public enum Status {
		ANALYZING, ANALYZED, FAILED
	}
}
