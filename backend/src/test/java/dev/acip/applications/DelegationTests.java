package dev.acip.applications;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

import dev.acip.applications.ApplicationService.Application;
import dev.acip.applications.ApplicationService.Delegation;
import dev.acip.applications.ApplicationService.Status;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/** Mode délégation : seules les règles fixées par l'utilisateur autorisent une approbation sans clic. */
class DelegationTests {

	private static Application app(Integer fit, int passed, String priority, String company) {
		return new Application(UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(), Status.PENDING_APPROVAL, null, null,
				null, null, null, null, null, null, null, Instant.now(), Instant.now(), "Poste", company, "https://x", "Paris",
				1, passed, 10, fit, priority, null, null, null);
	}

	@Test
	void disabledByDefaultAndEveryRuleMustHold() {
		Delegation off = new Delegation(false, 70, 9, List.of("HAUTE"), List.of(), 3);
		assertThat(off.allows(app(90, 10, "HAUTE", "Exemple SA"), 0)).isFalse();
		Delegation on = new Delegation(true, 70, 9, List.of("HAUTE"), List.of("Exemple SA"), 3);
		assertThat(on.allows(app(90, 10, "HAUTE", "Exemple SA"), 0)).isTrue();
		assertThat(on.allows(app(60, 10, "HAUTE", "Exemple SA"), 0)).as("adéquation trop basse").isFalse();
		assertThat(on.allows(app(90, 8, "HAUTE", "Exemple SA"), 0)).as("tests ATS insuffisants").isFalse();
		assertThat(on.allows(app(90, 10, "MOYENNE", "Exemple SA"), 0)).as("priorité").isFalse();
		assertThat(on.allows(app(90, 10, "HAUTE", "Autre SA"), 0)).as("entreprise non autorisée").isFalse();
		assertThat(on.allows(app(90, 10, "HAUTE", "Exemple SA"), 3)).as("limite par jour").isFalse();
		assertThat(on.allows(app(null, 10, "HAUTE", "Exemple SA"), 0)).as("adéquation inconnue").isFalse();
	}
}
