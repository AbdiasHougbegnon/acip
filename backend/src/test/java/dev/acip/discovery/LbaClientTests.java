package dev.acip.discovery;

import java.util.List;

import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

import static org.assertj.core.api.Assertions.assertThat;

/** Lecture d'une réponse de GET /job/v1/search, au format de la spécification OpenAPI publiée. */
public class LbaClientTests {

	public static final String RESPONSE = """
			{"jobs":[{"identifier":{"id":"abc123","partner_label":"La bonne alternance","partner_job_id":"abc123"},
			  "workplace":{"name":"EXEMPLE SA","brand":null,"legal_name":"EXEMPLE SA","location":{"address":"1 rue de l'Exemple 92100 Boulogne-Billancourt","geopoint":{"type":"Point","coordinates":[2.24,48.83]}}},
			  "apply":{"url":"https://labonnealternance.apprentissage.beta.gouv.fr/emploi/abc123","recipient_id":"x"},
			  "contract":{"start":"2027-09-01T00:00:00.000Z","duration":24,"type":["Apprentissage"],"remote":"hybrid"},
			  "offer":{"title":"Administrateur systèmes et réseaux (H/F)","description":"Vous administrerez le parc Windows et Linux.",
			    "desired_skills":["Linux","Active Directory"],"to_be_acquired_skills":["Intune"],"publication":{"creation":"2026-12-10T08:00:00.000Z"},
			    "target_diploma":{"european":"7","label":"Master, titre ingénieur"}},
			  "is_delegated":false}],
			 "recruiters":[],"warnings":[]}""";

	@Test
	void readsTheOfferFieldsAndBuildsTheTextAnalysedLater() {
		List<LbaClient.Job> jobs = LbaClient.parse(JsonMapper.builder().build().readTree(RESPONSE));
		assertThat(jobs).hasSize(1);
		LbaClient.Job job = jobs.get(0);
		assertThat(job.id()).isEqualTo("abc123");
		assertThat(job.company()).isEqualTo("EXEMPLE SA");
		assertThat(job.durationMonths()).isEqualTo(24);
		assertThat(job.applyUrl()).startsWith("https://labonnealternance");
		String text = LbaClient.asText(job);
		assertThat(text).contains("Intitulé : Administrateur systèmes et réseaux (H/F)", "Entreprise : EXEMPLE SA",
				"Contrat : Alternance (Apprentissage)", "Compétences : Linux, Active Directory, Intune",
				"Diplôme visé : Master, titre ingénieur", "Vous administrerez le parc");
	}
}
