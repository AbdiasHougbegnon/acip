package dev.acip.applications;

import java.util.List;
import java.util.UUID;

import dev.acip.applications.ApplicationService.Application;
import dev.acip.applications.ApplicationService.Event;
import dev.acip.applications.ApplicationService.Status;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** Candidatures : liste, détail, historique, décisions (approuver, refuser, attendre, corriger), envoi, réponse. */
@RestController
@RequestMapping("/api/v1/applications")
class ApplicationController {

	private final ApplicationService applications;

	ApplicationController(ApplicationService applications) {
		this.applications = applications;
	}

	record Decision(String note) {
	}

	record Submission(String channel, String proof) {
	}

	record Response(Status kind, String note) {
	}

	@GetMapping
	List<Application> list(@RequestParam(required = false) Status status) {
		return this.applications.list(status);
	}

	@GetMapping("/{id}")
	Application get(@PathVariable UUID id) {
		return this.applications.get(id);
	}

	@GetMapping("/{id}/events")
	List<Event> events(@PathVariable UUID id) {
		return this.applications.events(id);
	}

	@PostMapping("/{id}/approve")
	Application approve(@PathVariable UUID id, @RequestBody(required = false) Decision decision) {
		return this.applications.approve(id, note(decision));
	}

	@PostMapping("/{id}/reject")
	Application reject(@PathVariable UUID id, @RequestBody(required = false) Decision decision) {
		return this.applications.reject(id, note(decision));
	}

	@PostMapping("/{id}/hold")
	Application hold(@PathVariable UUID id, @RequestBody(required = false) Decision decision) {
		return this.applications.hold(id, note(decision));
	}

	@PostMapping("/{id}/correction")
	Application correction(@PathVariable UUID id, @RequestBody(required = false) Decision decision) {
		return this.applications.requestCorrection(id, note(decision));
	}

	@PostMapping("/{id}/submit")
	Application submit(@PathVariable UUID id) {
		return this.applications.startSubmission(id);
	}

	@PostMapping("/{id}/submitted")
	Application submitted(@PathVariable UUID id, @RequestBody(required = false) Submission submission) {
		return this.applications.submitted(id, submission == null ? null : submission.channel(),
				submission == null ? null : submission.proof());
	}

	@PostMapping("/{id}/response")
	Application response(@PathVariable UUID id, @RequestBody Response response) {
		return this.applications.response(id, response.kind(), response.note());
	}

	private static String note(Decision decision) {
		return decision == null || decision.note() == null || decision.note().isBlank() ? null : decision.note().strip();
	}
}
