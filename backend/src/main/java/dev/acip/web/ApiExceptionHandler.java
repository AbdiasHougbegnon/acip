package dev.acip.web;

import dev.acip.aitasks.application.AiTaskNotFoundException;
import dev.acip.aitasks.application.LeaseConflictException;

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
}
