package dev.acip.offers.api;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class ProvisionalTitleTests {

	@Test
	void theFirstLineIsShownWithoutTheNoiseOfTheSite() {
		assertThat(OfferController.provisionalTitle(
				"\n Offre Emploi CDI Ingénieur Réseau Paris (75) - Recrutement par Exemple SA | Site\nMissions"))
			.isEqualTo("Ingénieur Réseau Paris (75)");
		assertThat(OfferController.provisionalTitle("Développeur H/F\nMissions")).isEqualTo("Développeur H/F");
		assertThat(OfferController.provisionalTitle("x".repeat(300))).hasSize(120);
		assertThat(OfferController.provisionalTitle("  \n")).isNull();
	}

}
