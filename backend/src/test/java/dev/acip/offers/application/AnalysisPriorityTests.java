package dev.acip.offers.application;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class AnalysisPriorityTests {

	@Test
	void studentOffersComeFirstAndSeniorOnesLast() {
		assertThat(OfferService.analysisPriority("Stagiaire Développeur H/F\nPoste senior à terme")).isEqualTo(5);
		assertThat(OfferService.analysisPriority("Alternance - Data Analyst")).isEqualTo(5);
		assertThat(OfferService.analysisPriority("Développeur Full Stack H/F")).isEqualTo(4);
		assertThat(OfferService.analysisPriority("Data Scientist Confirmé H/F")).isEqualTo(3);
		assertThat(OfferService.analysisPriority("Architecte Cybersécurité")).isEqualTo(3);
		assertThat(OfferService.analysisPriority("")).isEqualTo(4);
	}
}
