package dev.acip.prep;

import java.util.UUID;

import dev.acip.prep.PrerequisiteService.Prerequisites;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** Prérequis à maîtriser avant l'entretien, par offre, et progression de révision cochée par l'utilisateur. */
@RestController
@RequestMapping("/api/v1/offers/{offerId}/prerequisites")
class PrerequisiteController {

	private final PrerequisiteService prerequisites;

	PrerequisiteController(PrerequisiteService prerequisites) {
		this.prerequisites = prerequisites;
	}

	record Mark(String key, boolean done) {
	}

	@GetMapping
	Prerequisites get(@PathVariable UUID offerId) {
		return this.prerequisites.forOffer(offerId);
	}

	@PutMapping
	Prerequisites mark(@PathVariable UUID offerId, @RequestBody Mark mark) {
		return this.prerequisites.mark(offerId, mark.key(), mark.done());
	}
}
