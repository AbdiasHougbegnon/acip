package dev.acip.applications;

import java.util.Properties;
import java.util.UUID;

import dev.acip.TestcontainersConfiguration;
import jakarta.mail.Multipart;
import jakarta.mail.Session;
import jakarta.mail.internet.MimeMessage;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** Offre qui demande un envoi par e-mail : après approbation, CV et lettre figés partent en pièces jointes. */
@Import(TestcontainersConfiguration.class)
@SpringBootTest(properties = { "spring.mail.host=smtp.test.invalid", "acip.mail.from=alex@example.org" })
class ApplicationEmailTests {

	@MockitoBean
	JavaMailSender mail;

	@Autowired
	JdbcClient jdbc;

	@Autowired
	ApplicationService applications;

	@Test
	void applyEmailIsFoundOnlyNearApplicationWords() {
		assertThat(FrozenDocuments.applyEmail("Envoyez votre CV et votre lettre à recrutement@exemple-sa.fr avant le 1er mars."))
			.contains("recrutement@exemple-sa.fr");
		assertThat(FrozenDocuments.applyEmail("Siège social : contact presse presse@exemple-sa.fr, noreply@exemple-sa.fr"))
			.contains("presse@exemple-sa.fr");
		assertThat(FrozenDocuments.applyEmail("Notre site : www.exemple-sa.fr. Équipe sympathique.")).isEmpty();
	}

	@Test
	void anApprovedOfferWithoutUrlIsSentByEmailWithTheFrozenDocuments() throws Exception {
		this.jdbc.sql("DELETE FROM application").update();
		this.jdbc.sql("DELETE FROM cv_version").update();
		this.jdbc.sql("DELETE FROM offer_match").update();
		this.jdbc.sql("DELETE FROM job_offer").update();
		UUID offer = UUID.randomUUID();
		this.jdbc.sql("""
				INSERT INTO job_offer (id, source, raw_text, text_sha256, title, company, status, analysis)
				VALUES (:id, 'TEXT', 'Alternance administrateur systèmes. Envoyez votre candidature à rh@exemple-sa.fr', :sha,
				        'Administrateur systèmes', 'Exemple SA', 'ANALYZED', '{}')""")
			.param("id", offer).param("sha", offer.toString()).update();
		this.jdbc.sql("""
				INSERT INTO cv_version (id, offer_id, version, status, profile_version, cv, report, ats_passed, ats_applicable)
				VALUES (:id, :offer, 1, 'READY', 1, CAST(:cv AS jsonb), '{"passed":10,"applicable":10}', 10, 10)""")
			.param("id", UUID.randomUUID()).param("offer", offer)
			.param("cv", "{\"title\":\"Administrateur\",\"header\":{\"firstName\":\"Alex\"},\"letter\":{\"salutation\":\"Madame, Monsieur,\","
					+ "\"paragraphs\":[\"Je souhaite rejoindre Exemple SA.\"],\"closing\":\"Cordialement.\",\"signature\":\"Alex Démo\"}}")
			.update();
		when(this.mail.createMimeMessage()).thenReturn(new MimeMessage(Session.getInstance(new Properties())));
		this.applications.openForReadyCvs();
		UUID id = this.applications.list(null).get(0).id();
		ApplicationService.Application sent = this.applications.approve(id, null);
		ApplicationService.Application app = this.applications.get(id);
		assertThat(app.status()).isEqualTo(ApplicationService.Status.SUBMITTED);
		assertThat(app.submissionChannel()).isEqualTo("EMAIL");
		ArgumentCaptor<MimeMessage> captor = ArgumentCaptor.forClass(MimeMessage.class);
		verify(this.mail).send(captor.capture());
		MimeMessage message = captor.getValue();
		message.saveChanges();
		assertThat(message.getAllRecipients()[0].toString()).isEqualTo("rh@exemple-sa.fr");
		assertThat(((Multipart) message.getContent()).getCount()).as("corps + CV + lettre").isEqualTo(3);
		assertThat(sent).isNotNull();
	}
}
