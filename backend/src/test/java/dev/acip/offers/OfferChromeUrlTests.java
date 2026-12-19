package dev.acip.offers;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.URI;

import dev.acip.offers.application.OfferService;
import org.junit.jupiter.api.Test;

/** Lecture des annonces par Chrome : une page de recherche Indeed qui désigne une annonce devient son lien direct. */
class OfferChromeUrlTests {

	@Test
	void anIndeedSearchPageThatSelectsAJobBecomesTheDirectJobLink() {
		assertThat(OfferService.normalizedRestrictedUrl(
				URI.create("https://fr.indeed.com/q-ai-engineer-emplois.html?vjk=bd3215f30f52a2ef")))
			.isEqualTo("https://fr.indeed.com/viewjob?jk=bd3215f30f52a2ef");
		assertThat(OfferService.normalizedRestrictedUrl(URI.create("https://fr.indeed.com/jobs?q=ai&l=Paris&vjk=ab12cd")))
			.isEqualTo("https://fr.indeed.com/viewjob?jk=ab12cd");
	}

	@Test
	void otherLinksAreLeftAsTheyAre() {
		assertThat(OfferService.normalizedRestrictedUrl(URI.create("https://fr.indeed.com/viewjob?jk=bd3215f30f52a2ef&vjk=1")))
			.isEqualTo("https://fr.indeed.com/viewjob?jk=bd3215f30f52a2ef&vjk=1");
		assertThat(OfferService.normalizedRestrictedUrl(URI.create("https://www.linkedin.com/jobs/view/123")))
			.isEqualTo("https://www.linkedin.com/jobs/view/123");
		assertThat(OfferService.normalizedRestrictedUrl(URI.create("https://fr.indeed.com/emplois?q=ai")))
			.isEqualTo("https://fr.indeed.com/emplois?q=ai");
	}

}
