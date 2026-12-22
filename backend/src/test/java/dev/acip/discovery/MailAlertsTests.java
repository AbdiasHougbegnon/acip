package dev.acip.discovery;

import java.util.Set;

import dev.acip.discovery.MailAlerts.Kind;
import dev.acip.discovery.MailAlerts.Mail;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class MailAlertsTests {

	@Test
	void anAlertIsRecognisedAndOnlyOfferLinksAreKept() {
		Mail mail = new Mail("HelloWork <alertes@mail.hellowork.com>", "3 nouvelles offres pour Administrateur systèmes",
				null, """
						<a href="https://www.hellowork.com/fr-fr/emplois/12345.html?utm=x">Administrateur systèmes</a>
						<a href="https://www.hellowork.com/fr-fr/emplois/12345.html?utm=x">doublon</a>
						<a href="https://www.exemple-sa.fr/carrieres/offre/987">Technicien réseau</a>
						<img src="https://www.hellowork.com/logo.png"/>
						<a href="https://www.hellowork.com/unsubscribe?u=1">Se désinscrire</a>""");
		assertThat(MailAlerts.classify(mail, Set.of())).isEqualTo(Kind.JOB_ALERT);
		assertThat(MailAlerts.offerLinks(mail)).containsExactly("https://www.hellowork.com/fr-fr/emplois/12345.html?utm=x",
				"https://www.exemple-sa.fr/carrieres/offre/987");
	}

	@Test
	void aRecruiterInvitationIsAnInterviewAndARefusalIsAResponse() {
		assertThat(MailAlerts.classify(new Mail("rh@exemple-sa.fr", "Convocation à un entretien", "Bonjour", null), Set.of()))
			.isEqualTo(Kind.INTERVIEW);
		assertThat(MailAlerts.classify(new Mail("rh@exemple-sa.fr", "Re: Alternance",
				"Suite à votre candidature, nous avons le regret de vous informer…", null), Set.of()))
			.isEqualTo(Kind.RESPONSE);
		assertThat(MailAlerts.classify(new Mail("ami@exemple.org", "Dîner samedi", "À bientôt", null), Set.of()))
			.isEqualTo(Kind.OTHER);
	}

	private static String tracked(String destination) {
		byte[] head = { 1, (byte) 0xC8, 5 };
		byte[] url = destination.getBytes(java.nio.charset.StandardCharsets.ISO_8859_1);
		byte[] all = java.util.Arrays.copyOf(head, head.length + url.length);
		System.arraycopy(url, 0, all, head.length, url.length);
		return "https://emails.hellowork.com/clic/AbC_123/3/0f0f/"
				+ java.util.Base64.getUrlEncoder().withoutPadding().encodeToString(all);
	}

	@Test
	void trackedLinksAreReadWithoutCallingTheTrackingServer() {
		String offer = "https://www.hellowork.com/fr-fr/emplois/86700001.html";
		Mail mail = new Mail("alerte@emails.hellowork.com", "Votre alerte Data : 18 nouvelles offres", null,
				"<a href='" + tracked("https://www.hellowork.com/fr-fr/") + "'></a>"
						+ "<a href='" + tracked(offer + "?utm_source=jobalert&utm_content=offre_titre") + "'>Data Engineer H/F</a>"
						+ "<a href='" + tracked(offer + "?utm_source=jobalert&utm_content=offre_bouton") + "'>Voir l'offre</a>"
						+ "<a href='" + tracked("https://www.hellowork.com/fr-fr/emploi/recherche.html?k=data") + "'>Tout voir</a>"
						+ "<a href='" + tracked("https://www.hellowork.com/fr-fr/unsubscribe?u=1") + "'>vous désabonner</a>");
		assertThat(MailAlerts.classify(mail, Set.of())).isEqualTo(Kind.JOB_ALERT);
		assertThat(MailAlerts.offerLinks(mail)).containsExactly(offer);
	}

	@Test
	void linkedInSearchAndSettingsLinksAreNotOffers() {
		Mail mail = new Mail("jobalerts-noreply@linkedin.com", "Ingénieur Systèmes (F/H) chez Exemple SA", null, """
				<a href="https://www.linkedin.com/comm/jobs/search-results/?keywords=x&amp;currentJobId=1234567890">Voir les offres</a>
				<a href="https://www.linkedin.com/comm/jobs/view/1234567890/?midToken=abc"></a>
				<a href="https://www.linkedin.com/comm/jobs/view/1234567890/?midToken=abc&amp;x=2">Ingénieur Systèmes</a>
				<a href="https://www.linkedin.com/comm/jobs/alerts?midToken=abc">Gérer les alertes</a>""");
		assertThat(MailAlerts.offerLinks(mail)).containsExactly("https://www.linkedin.com/jobs/view/1234567890/");
	}

	@Test
	void anEmployerAlertKeepsItsOffersOnly() {
		Mail mail = new Mail("noreply@alertes.groupe.exemple.fr", "Recrutement : nouvelle(s) offre(s) d'emploi", null, """
				<a href="https://groupe.exemple.fr/emploi-carriere/offre-emploi/stage-architecte-h-f">Stage</a>
				<a href="https://groupe.exemple.fr/emploi-carriere/toutes-offres-emploi/france">Toutes</a>
				<a href="https://groupe.exemple.fr/emploi-carriere">Espace carrière</a>
				<a href="https://groupe.exemple.fr/mail/alerts/job/activate/1?t=2">Activer</a>""");
		assertThat(MailAlerts.classify(mail, Set.of("alertes.groupe.exemple.fr"))).isEqualTo(Kind.JOB_ALERT);
		assertThat(MailAlerts.offerLinks(mail)).containsExactly("https://groupe.exemple.fr/emploi-carriere/offre-emploi/stage-architecte-h-f");
		assertThat(MailAlerts.announcesOffers(mail)).isTrue();
		assertThat(MailAlerts.announcesOffers(new Mail("a@indeed.com", "Votre alerte emploi DevOps est maintenant active", null, null))).isFalse();
	}

	@Test
	void anAppointmentWithoutHiringContextIsNotAnInterview() {
		assertThat(MailAlerts.classify(new Mail("info@organisme.exemple.fr", "Confirmation de votre rendez-vous", "À bientôt", null), Set.of()))
			.isEqualTo(Kind.OTHER);
		assertThat(MailAlerts.classify(new Mail("rh@exemple-sa.fr", "Proposition de rendez-vous", "Pour le poste d'administrateur", null), Set.of()))
			.isEqualTo(Kind.INTERVIEW);
	}

	@Test
	void extraAlertSendersComeFromTheConfiguration() {
		Mail mail = new Mail("jobs@carrieres.exemple.fr", "Nouvelle offre", "https://carrieres.exemple.fr/offre/1 ", null);
		assertThat(MailAlerts.classify(mail, Set.of())).isNotEqualTo(Kind.JOB_ALERT);
		assertThat(MailAlerts.classify(mail, Set.of("exemple.fr"))).isEqualTo(Kind.JOB_ALERT);
	}
}
