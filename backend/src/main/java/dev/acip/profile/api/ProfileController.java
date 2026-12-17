package dev.acip.profile.api;

import java.io.IOException;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

import dev.acip.profile.application.InvalidUploadException;
import dev.acip.profile.application.ProfileDocumentService;
import dev.acip.profile.application.ProfileDocumentService.Extraction;
import dev.acip.profile.application.ProfileService;
import dev.acip.profile.application.ProfileService.VersionedProfile;
import dev.acip.profile.domain.ProfileData;
import dev.acip.profile.domain.ProfileDocument;
import dev.acip.profile.domain.ProfileDocument.DocumentKind;
import dev.acip.profile.domain.ProfileDocument.ExtractionStatus;
import dev.acip.profile.infrastructure.JdbcProfileStore.StoredQuestion;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;

import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

/** API du profil utilisée par l'interface : profil, documents versionnés, photo, questions « À compléter ». */
@RestController
@RequestMapping("/api/v1/profile")
class ProfileController {

	private final ProfileService profiles;

	private final ProfileDocumentService documents;

	ProfileController(ProfileService profiles, ProfileDocumentService documents) {
		this.profiles = profiles;
		this.documents = documents;
	}

	@GetMapping
	VersionedProfile get() {
		return this.profiles.get();
	}

	record SaveRequest(@NotNull @Valid ProfileData data, int version) {
	}

	@PutMapping
	VersionedProfile save(@Valid @RequestBody SaveRequest request) {
		return this.profiles.save(request.data(), request.version());
	}

	// --- Documents et photo ---

	record DocumentView(UUID id, DocumentKind kind, int version, String filename, String mediaType, long sizeBytes,
			boolean active, Instant uploadedAt, ExtractionStatus extractionStatus, String extractionError) {

		static DocumentView of(ProfileDocument d) {
			return new DocumentView(d.id(), d.kind(), d.version(), d.originalFilename(), d.mediaType(), d.sizeBytes(),
					d.active(), d.uploadedAt(), d.extractionStatus(), d.extractionError());
		}
	}

	@GetMapping("/documents")
	List<DocumentView> list(@RequestParam DocumentKind kind) {
		return this.documents.list(kind).stream().map(DocumentView::of).toList();
	}

	@PostMapping(path = "/documents", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
	@ResponseStatus(HttpStatus.CREATED)
	DocumentView upload(@RequestParam DocumentKind kind, @RequestParam("file") MultipartFile file) throws IOException {
		if (file.isEmpty()) {
			throw new InvalidUploadException("Fichier vide.");
		}
		return DocumentView.of(this.documents.upload(kind, file.getOriginalFilename(), file.getBytes()));
	}

	@GetMapping("/documents/{id}")
	DocumentView document(@PathVariable UUID id) {
		return DocumentView.of(this.documents.get(id));
	}

	@GetMapping("/documents/{id}/extraction")
	Extraction extraction(@PathVariable UUID id) {
		return this.documents.extraction(id);
	}

	@GetMapping("/documents/{id}/file")
	ResponseEntity<byte[]> file(@PathVariable UUID id) {
		ProfileDocument document = this.documents.get(id);
		return fileResponse(document, document.kind() == DocumentKind.PHOTO);
	}

	@PostMapping("/documents/{id}/activate")
	DocumentView activate(@PathVariable UUID id) {
		return DocumentView.of(this.documents.activate(id));
	}

	@DeleteMapping("/documents/{id}")
	ResponseEntity<Void> delete(@PathVariable UUID id) {
		this.documents.delete(id);
		return ResponseEntity.noContent().build();
	}

	@GetMapping("/photo")
	ResponseEntity<byte[]> photo() {
		return fileResponse(this.documents.activePhoto(), true);
	}

	// --- Questions « À compléter » proposées par l'extraction ---

	@GetMapping("/questions")
	List<StoredQuestion> questions() {
		return this.documents.questions();
	}

	record QuestionUpdate(@NotNull @Pattern(regexp = "OPEN|DONE|DISMISSED") String status) {
	}

	@PatchMapping("/questions/{id}")
	ResponseEntity<Void> updateQuestion(@PathVariable UUID id, @Valid @RequestBody QuestionUpdate update) {
		return this.documents.updateQuestion(id, update.status()) ? ResponseEntity.noContent().build()
				: ResponseEntity.notFound().build();
	}

	private ResponseEntity<byte[]> fileResponse(ProfileDocument document, boolean inline) {
		ContentDisposition disposition = (inline ? ContentDisposition.inline() : ContentDisposition.attachment())
			.filename(document.originalFilename(), java.nio.charset.StandardCharsets.UTF_8)
			.build();
		return ResponseEntity.ok()
			.header(HttpHeaders.CONTENT_TYPE, document.mediaType())
			.header(HttpHeaders.CONTENT_DISPOSITION, disposition.toString())
			.header("X-Content-Type-Options", "nosniff")
			.header(HttpHeaders.CACHE_CONTROL, "no-store")
			.body(this.documents.content(document));
	}
}
