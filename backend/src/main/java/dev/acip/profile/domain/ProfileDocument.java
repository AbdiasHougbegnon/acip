package dev.acip.profile.domain;

import java.time.Instant;
import java.util.UUID;

/** Un fichier téléversé (document source ou photo), sans son contenu. */
public record ProfileDocument(
		UUID id,
		DocumentKind kind,
		int version,
		String originalFilename,
		String mediaType,
		long sizeBytes,
		String sha256,
		String storageName,
		boolean active,
		Instant uploadedAt,
		ExtractionStatus extractionStatus,
		UUID extractionTaskId,
		String extractionResultJson,
		String extractionError) {

	public enum DocumentKind {
		SOURCE, PHOTO
	}

	public enum ExtractionStatus {
		PENDING, DONE, FAILED
	}
}
