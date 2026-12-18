package dev.acip.web;

import dev.acip.aitasks.application.AiTaskNotFoundException;
import dev.acip.applications.ApplicationService;
import dev.acip.aitasks.application.LeaseConflictException;
import dev.acip.cv.application.CvService;
import dev.acip.offers.application.InvalidOfferException;
import dev.acip.offers.application.OfferService;
import dev.acip.profile.application.InvalidUploadException;
import dev.acip.profile.application.ProfileExceptions;

import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

/** Traduit les erreurs métier en réponses RFC 9457 (problem+json). */
@RestControllerAdvice
class ApiExceptionHandler {

	@ExceptionHandler(LeaseConflictException.class)
	ProblemDetail leaseConflict(LeaseConflictException ex) {
		ProblemDetail problem = ProblemDetail.forStatusAndDetail(HttpStatus.CONFLICT, ex.getMessage());
		problem.setTitle("Bail invalide");
		return problem;
	}

	@ExceptionHandler(AiTaskNotFoundException.class)
	ProblemDetail notFound(AiTaskNotFoundException ex) {
		ProblemDetail problem = ProblemDetail.forStatusAndDetail(HttpStatus.NOT_FOUND, ex.getMessage());
		problem.setTitle("Introuvable");
		return problem;
	}

	@ExceptionHandler(InvalidUploadException.class)
	ProblemDetail invalidUpload(InvalidUploadException ex) {
		ProblemDetail problem = ProblemDetail.forStatusAndDetail(HttpStatus.UNPROCESSABLE_CONTENT, ex.getMessage());
		problem.setTitle("Fichier refusé");
		return problem;
	}

	@ExceptionHandler(ProfileExceptions.VersionConflict.class)
	ProblemDetail profileConflict(ProfileExceptions.VersionConflict ex) {
		ProblemDetail problem = ProblemDetail.forStatusAndDetail(HttpStatus.CONFLICT, ex.getMessage());
		problem.setTitle("Profil modifié entre-temps");
		return problem;
	}

	@ExceptionHandler(ProfileExceptions.DocumentNotFound.class)
	ProblemDetail documentNotFound(ProfileExceptions.DocumentNotFound ex) {
		ProblemDetail problem = ProblemDetail.forStatusAndDetail(HttpStatus.NOT_FOUND, ex.getMessage());
		problem.setTitle("Introuvable");
		return problem;
	}

	@ExceptionHandler(InvalidOfferException.class)
	ProblemDetail invalidOffer(InvalidOfferException ex) {
		ProblemDetail problem = ProblemDetail.forStatusAndDetail(HttpStatus.UNPROCESSABLE_CONTENT, ex.getMessage());
		problem.setTitle("Offre refusée");
		return problem;
	}

	@ExceptionHandler(OfferService.OfferNotFoundException.class)
	ProblemDetail offerNotFound(OfferService.OfferNotFoundException ex) {
		ProblemDetail problem = ProblemDetail.forStatusAndDetail(HttpStatus.NOT_FOUND, ex.getMessage());
		problem.setTitle("Introuvable");
		return problem;
	}

	@ExceptionHandler(CvService.CvException.class)
	ProblemDetail cv(CvService.CvException ex) {
		ProblemDetail problem = ProblemDetail.forStatusAndDetail(HttpStatus.UNPROCESSABLE_CONTENT, ex.getMessage());
		problem.setTitle("CV indisponible");
		return problem;
	}

	@ExceptionHandler(ApplicationService.ApplicationException.class)
	ProblemDetail application(ApplicationService.ApplicationException ex) {
		ProblemDetail problem = ProblemDetail.forStatusAndDetail(HttpStatus.UNPROCESSABLE_CONTENT, ex.getMessage());
		problem.setTitle("Candidature");
		return problem;
	}
}
