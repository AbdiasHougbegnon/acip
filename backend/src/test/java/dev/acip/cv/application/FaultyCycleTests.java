package dev.acip.cv.application;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

import tools.jackson.databind.json.JsonMapper;

class FaultyCycleTests {

	private final JsonMapper json = JsonMapper.builder().build();

	private boolean faulty(String cv, String company) {
		return CvService.faulty(this.json.readTree(cv), company);
	}

	@Test
	void theHiringCompanyInAPastExperienceIsAFault() {
		String cv = """
				{"summary":"Je souhaite rejoindre Démo Conseil.","checks":[],
				 "experiences":[{"company":"Atelier Test","title":"Stagiaire","bullets":["%s"]}]}""";
		assertThat(faulty(cv.formatted("Tests de l'assistant chez Démo Conseil."), "Démo Conseil")).isTrue();
		assertThat(faulty(cv.formatted("Tests de l'assistant"), "Démo Conseil")).as("accroche seule").isFalse();
		assertThat(faulty(cv.formatted("Démonstration interne"), "Démo")).as("mot plus long").isFalse();
		assertThat(faulty(cv.formatted("Tests"), null)).isFalse();
	}

	@Test
	void aRealFormerEmployerMayBeCited() {
		assertThat(faulty("""
				{"experiences":[{"company":"Démo Conseil","title":"Stagiaire","bullets":["Support chez Démo Conseil"]}]}""",
				"Démo Conseil")).isFalse();
	}
}
