package dev.acip.discovery;

import java.util.List;

import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

import static org.assertj.core.api.Assertions.assertThat;

/** Lecture des réponses publiques Greenhouse, Lever et SmartRecruiters (formats publiés). */
class CareersClientTests {

	private final JsonMapper json = JsonMapper.builder().build();

	@Test
	void greenhouseContentIsUnescapedToText() {
		List<LbaClient.Job> jobs = CareersClient.greenhouse(this.json.readTree("""
				{"jobs":[{"id":42,"title":"Alternance Administrateur systèmes","absolute_url":"https://boards.greenhouse.io/exemple/jobs/42",
				  "location":{"name":"Paris, France"},"updated_at":"2026-12-01T10:00:00-05:00",
				  "content":"&lt;p&gt;Vous administrerez &lt;strong&gt;Linux&lt;/strong&gt;.&lt;/p&gt;"}]}"""), "Exemple SA");
		assertThat(jobs.get(0).id()).isEqualTo("gh-42");
		assertThat(jobs.get(0).description()).isEqualTo("Vous administrerez Linux.");
		assertThat(jobs.get(0).address()).isEqualTo("Paris, France");
	}

	@Test
	void leverListsAreKept() {
		List<LbaClient.Job> jobs = CareersClient.lever(this.json.readTree("""
				[{"id":"abc","text":"Apprenti DevOps","hostedUrl":"https://jobs.lever.co/exemple/abc","createdAt":1765000000000,
				  "categories":{"location":"Paris","commitment":"Apprenticeship"},"descriptionPlain":"Rejoignez l'équipe.",
				  "lists":[{"text":"Missions","content":"<li>CI/CD</li><li>Kubernetes</li>"}]}]"""), "Exemple SA");
		assertThat(jobs.get(0).description()).contains("Rejoignez l'équipe.", "Missions", "CI/CD", "Kubernetes");
		assertThat(jobs.get(0).contractTypes()).isEqualTo("Apprenticeship");
	}

	@Test
	void smartRecruitersBuildsThePublicUrl() {
		List<LbaClient.Job> jobs = CareersClient.smartRecruiters(this.json.readTree("""
				{"content":[{"id":"744000","name":"Alternant Réseaux","location":{"city":"Nanterre","country":"fr"},
				  "typeOfEmployment":{"label":"Alternance"},"releasedDate":"2026-12-02T08:00:00.000Z"}]}"""), "Exemple SA", "ExempleSA");
		assertThat(jobs.get(0).applyUrl()).isEqualTo("https://jobs.smartrecruiters.com/ExempleSA/744000");
		assertThat(jobs.get(0).address()).isEqualTo("Nanterre, fr");
	}
}
