package dev.acip.offers;

import dev.acip.offers.application.InvalidOfferException;
import dev.acip.offers.application.OfferPages;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** Règles de lecture des pages d'offres : sites refusés, robots.txt, extraction du texte. */
class OfferPagesTests {

	private final JsonMapper json = JsonMapper.builder().build();

	@Test
	void onlyLinkedinIndeedAndGlassdoorAreRestrictedHosts() {
		assertThat(OfferPages.isRestrictedHost("fr.indeed.com")).isTrue();
		assertThat(OfferPages.isRestrictedHost("www.linkedin.com")).isTrue();
		assertThat(OfferPages.isRestrictedHost("glassdoor.fr")).isTrue();
		assertThat(OfferPages.isRestrictedHost("www.hellowork.com")).isFalse();
		assertThat(OfferPages.isRestrictedHost("notindeed.com")).isFalse();
	}

	@Test
	void restrictedSitesAreAcceptedOnlyWhenTheUserAllowsThem() {
		assertThat(OfferPages.checkUrl("https://www.linkedin.com/jobs/view/123", true).getHost())
			.isEqualTo("www.linkedin.com");
		assertThat(OfferPages.checkUrl("https://fr.indeed.com/viewjob?jk=abc", true).getHost()).isEqualTo("fr.indeed.com");
		assertThatThrownBy(() -> OfferPages.checkUrl("ftp://www.linkedin.com/x", true))
			.isInstanceOf(InvalidOfferException.class);
	}

	@Test
	void sitesThatForbidAutomatedReadingAreRefusedWithAClearMessage() {
		assertThatThrownBy(() -> OfferPages.checkUrl("https://www.linkedin.com/jobs/view/123"))
			.isInstanceOf(InvalidOfferException.class)
			.hasMessageContaining("colle-le");
		assertThatThrownBy(() -> OfferPages.checkUrl("https://fr.indeed.com/viewjob?jk=abc"))
			.isInstanceOf(InvalidOfferException.class);
		assertThatThrownBy(() -> OfferPages.checkUrl("ftp://exemple.fr/offre"))
			.isInstanceOf(InvalidOfferException.class);
		assertThatThrownBy(() -> OfferPages.checkUrl("https://user:pass@exemple.fr/offre"))
			.isInstanceOf(InvalidOfferException.class);
		assertThat(OfferPages.checkUrl("https://carrieres.exemple.fr/offres/42").getHost())
			.isEqualTo("carrieres.exemple.fr");
	}

	@Test
	void robotsTxtIsRespected() {
		String robots = """
				User-agent: *
				Disallow: /candidature/
				Allow: /candidature/offres/
				Disallow: /*.pdf$

				User-agent: AutreRobot
				Disallow: /
				""";
		assertThat(OfferPages.robotsAllows(robots, "/offres/42")).isTrue();
		assertThat(OfferPages.robotsAllows(robots, "/candidature/postuler")).isFalse();
		assertThat(OfferPages.robotsAllows(robots, "/candidature/offres/42")).isTrue();
		assertThat(OfferPages.robotsAllows(robots, "/fiche.pdf")).isFalse();
		assertThat(OfferPages.robotsAllows("User-agent: *\nDisallow: /", "/offres/42")).isFalse();
		assertThat(OfferPages.robotsAllows("User-agent: *\nDisallow: /\n\nUser-agent: ACIP\nAllow: /", "/x")).isTrue();
		assertThat(OfferPages.robotsAllows("", "/x")).isTrue();
	}

	@Test
	void jobPostingDataIsPreferredToThePageLayout() {
		String html = """
				<html><head><title>Carrières</title>
				<script type="application/ld+json">
				{"@context":"https://schema.org","@graph":[{"@type":"Organization","name":"X"},
				 {"@type":"JobPosting","title":"Alternant développeur Java",
				  "hiringOrganization":{"@type":"Organization","name":"Exemple SA"},
				  "jobLocation":{"@type":"Place","address":{"addressLocality":"Nanterre"}},
				  "employmentType":"APPRENTICESHIP",
				  "description":"<p>Vous développerez des API REST en <b>Java</b> et Spring Boot au sein d'une équipe de dix personnes, avec des tests automatisés et une intégration continue.</p>"}]}
				</script></head>
				<body><nav>Menu</nav><main>Autre contenu</main></body></html>""";
		String text = OfferPages.extractText(html, "https://exemple.fr/offre", this.json);
		assertThat(text).startsWith("Alternant développeur Java").contains("Exemple SA", "Nanterre", "API REST en Java");
		assertThat(text).doesNotContain("<p>").doesNotContain("Menu");
	}

	@Test
	void withoutStructuredDataTheMainContentIsKeptAndChromeRemoved() {
		String html = """
				<html><head><title>Offre - Alternance data</title><style>p{}</style></head><body>
				<header>Logo</header><nav>Accueil Offres</nav>
				<main><h1>Alternance data analyst</h1><p>Missions : tableaux de bord, SQL, Python.</p></main>
				<footer>Mentions légales</footer><script>tracker()</script></body></html>""";
		String text = OfferPages.extractText(html, "https://exemple.fr", this.json);
		assertThat(text).contains("Offre - Alternance data", "Alternance data analyst", "SQL, Python");
		assertThat(text).doesNotContain("Logo", "Accueil", "Mentions légales", "tracker");
	}
}
