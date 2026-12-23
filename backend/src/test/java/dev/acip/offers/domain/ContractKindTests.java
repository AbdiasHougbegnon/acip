package dev.acip.offers.domain;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import static org.assertj.core.api.Assertions.assertThat;

class ContractKindTests {

	@ParameterizedTest
	@CsvSource(nullValues = "-", value = { "-,Stagiaire IA H/F,texte,STAGE", "CDI,Stage - Data H/F,texte,STAGE",
			"AUTRE,Alternant développeur,texte,ALTERNANCE", "ALTERNANCE,Stage ou alternance Data,texte,ALTERNANCE",
			"-,Data Engineer,Poste en CDI à Paris,CDI", "CDD,Technicien,CDI possible,CDD",
			"-,Data Engineer,FULL_TIME,EMPLOI", "FREELANCE,Consultant,texte,EMPLOI",
			"-,Data Engineer,Un premier stage est apprécié,EMPLOI", "-,-,Stage - Analyste H/F,STAGE",
			"-,Analyste,INTERN,STAGE", "STAGE,Analyste,texte,STAGE" })
	void theTitleThenTheAnalysisThenTheTextDecide(String type, String title, String text, ContractKind expected) {
		assertThat(ContractKind.of(type, title, text)).isEqualTo(expected);
	}

}
