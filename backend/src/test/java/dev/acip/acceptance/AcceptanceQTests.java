package dev.acip.acceptance;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.when;

import java.net.ServerSocket;
import java.net.URI;
import java.util.Properties;

import com.icegreen.greenmail.user.GreenMailUser;
import com.icegreen.greenmail.util.GreenMail;
import com.icegreen.greenmail.util.ServerSetup;
import dev.acip.TestcontainersConfiguration;
import dev.acip.discovery.MailWatcher;
import dev.acip.offers.application.OfferFetcher;
import jakarta.mail.Session;
import jakarta.mail.internet.InternetAddress;
import jakarta.mail.internet.MimeMessage;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

/**
 * Critère Q — Réactivité : une alerte e-mail reçue déclenche l'analyse de l'offre et sa mise en file, sans action de
 * l'utilisateur. Serveur IMAP de test (GreenMail) et alertes fictives ; la page de l'offre est simulée.
 */
@Import(TestcontainersConfiguration.class)
@SpringBootTest
class AcceptanceQTests {

	private static final String OFFER_TEXT = """
			Alternance Administrateur systèmes et réseaux (H/F) — Exemple SA, Paris.
			Missions : superviser le parc de postes et de serveurs, gérer les comptes et les accès, automatiser les
			déploiements avec PowerShell, assurer le support de niveau 2. Profil : Bac+3 en informatique, rythme 3 jours
			en entreprise et 2 jours en formation. Contrat d'apprentissage de 12 à 24 mois, démarrage en septembre.""";

	private static final GreenMail GREEN_MAIL;

	private static final GreenMailUser MAILBOX;

	static {
		int port;
		try (ServerSocket free = new ServerSocket(0)) {
			port = free.getLocalPort();
		}
		catch (java.io.IOException ex) {
			throw new IllegalStateException(ex);
		}
		GREEN_MAIL = new GreenMail(new ServerSetup(port, "127.0.0.1", ServerSetup.PROTOCOL_IMAP));
		MAILBOX = GREEN_MAIL.setUser("candidat@exemple.org", "candidat", "secret");
		GREEN_MAIL.start();
	}

	@DynamicPropertySource
	static void imap(DynamicPropertyRegistry registry) {
		registry.add("acip.imap.host", () -> "127.0.0.1");
		registry.add("acip.imap.port", () -> GREEN_MAIL.getImap().getPort());
		registry.add("acip.imap.user", () -> "candidat");
		registry.add("acip.imap.password", () -> "secret");
		registry.add("acip.imap.ssl", () -> "false");
	}

	@AfterAll
	static void stopServer() {
		GREEN_MAIL.stop();
	}

	@MockitoBean
	OfferFetcher fetcher;

	@Autowired
	MailWatcher mailWatcher;

	@Autowired
	JdbcClient jdbc;

	@BeforeEach
	void clean() throws Exception {
		this.jdbc.sql("DELETE FROM discovery_run").update();
		this.jdbc.sql("DELETE FROM notification").update();
		this.jdbc.sql("DELETE FROM mail_seen").update();
		this.jdbc.sql("DELETE FROM cv_version").update();
		this.jdbc.sql("DELETE FROM offer_match").update();
		this.jdbc.sql("DELETE FROM job_offer").update();
		this.jdbc.sql("DELETE FROM agent_run WHERE task_id IN (SELECT id FROM ai_task WHERE type = 'offer.analyze')").update();
		this.jdbc.sql("DELETE FROM ai_task WHERE type = 'offer.analyze'").update();
		GREEN_MAIL.purgeEmailFromAllMailboxes();
		when(this.fetcher.checkUrl(anyString())).thenAnswer(call -> URI.create(call.getArgument(0)));
		when(this.fetcher.fetchText(anyString())).thenReturn(OFFER_TEXT);
		when(this.fetcher.allowsRestricted()).thenReturn(false);
	}

	@Test
	void acceptanceQ_anAlertEmailTriggersTheAnalysisAndQueuesItWithoutAnyAction() throws Exception {
		deliver("alerte@hellowork.com", "Nouvelles offres d'alternance pour vous", "<p>3 nouvelles offres</p>"
				+ "<a href=\"https://www.hellowork.com/fr-fr/emplois/12345678.html\">Alternance Administrateur systèmes</a>"
				+ "<a href=\"https://www.hellowork.com/fr-fr/desinscription/abc\">Se désinscrire</a>");

		this.mailWatcher.poll();

		assertThat(count("SELECT count(*) FROM job_offer")).as("l'offre de l'alerte est importée").isEqualTo(1);
		assertThat(count("""
				SELECT count(*) FROM ai_task t JOIN job_offer o ON t.payload->>'offerId' = o.id::text
				WHERE t.type = 'offer.analyze' AND t.status = 'PENDING'""")).as("son analyse est mise en file").isEqualTo(1);
		assertThat(count("SELECT count(*) FROM notification WHERE type = 'NEW_OFFERS'")).isEqualTo(1);
		assertThat(count("SELECT count(*) FROM mail_seen")).isEqualTo(1);

		this.mailWatcher.poll();
		assertThat(count("SELECT count(*) FROM job_offer")).as("le même e-mail n'est jamais traité deux fois").isEqualTo(1);
		assertThat(count("SELECT count(*) FROM ai_task WHERE type = 'offer.analyze'")).isEqualTo(1);
	}

	@Test
	void acceptanceQ_aRecruiterInvitationNotifiesWithoutCreatingAnOffer() throws Exception {
		deliver("recrutement@exemple-sa.fr", "Entretien pour votre candidature — Alternance systèmes",
				"<p>Bonjour, nous souhaitons vous rencontrer en entretien. Quelles sont vos disponibilités ?</p>");

		this.mailWatcher.poll();

		assertThat(count("SELECT count(*) FROM notification WHERE type = 'INTERVIEW'")).isEqualTo(1);
		assertThat(count("SELECT count(*) FROM job_offer")).isZero();
	}

	@Test
	void acceptanceQ_anAlertWhoseLinksAreUnreadableWarnsTheUser() throws Exception {
		deliver("alerte@emails.hellowork.com", "Votre alerte Data : 18 nouvelles offres",
				"<a href=\"https://emails.hellowork.com/clic/opaque\">Data Engineer H/F</a>");

		this.mailWatcher.poll();

		assertThat(count("SELECT count(*) FROM job_offer")).isZero();
		assertThat(count("SELECT count(*) FROM notification WHERE type = 'MANUAL_OFFER'")).isEqualTo(1);
	}

	private void deliver(String from, String subject, String html) throws Exception {
		MimeMessage message = new MimeMessage(Session.getInstance(new Properties()));
		message.setFrom(new InternetAddress(from));
		message.setRecipients(MimeMessage.RecipientType.TO, "candidat@exemple.org");
		message.setSubject(subject, "UTF-8");
		message.setContent(html, "text/html; charset=UTF-8");
		message.saveChanges();
		MAILBOX.deliver(message);
	}

	private long count(String sql) {
		return this.jdbc.sql(sql).query(Long.class).single();
	}

}
