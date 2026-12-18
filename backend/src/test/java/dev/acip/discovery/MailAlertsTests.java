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

	@Test
	void extraAlertSendersComeFromTheConfiguration() {
		Mail mail = new Mail("jobs@carrieres.exemple.fr", "Nouvelle offre", "https://carrieres.exemple.fr/offre/1 ", null);
		assertThat(MailAlerts.classify(mail, Set.of())).isNotEqualTo(Kind.JOB_ALERT);
		assertThat(MailAlerts.classify(mail, Set.of("exemple.fr"))).isEqualTo(Kind.JOB_ALERT);
	}
}
