package dev.acip.discovery;

import java.util.List;
import java.util.Set;
import java.util.UUID;

import dev.acip.TestcontainersConfiguration;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.simple.JdbcClient;

import static org.assertj.core.api.Assertions.assertThat;

/** Sources en base, passage tracé, source sans clé marquée « ignorée » (rien n'est simulé), pilote automatique. */
@Import(TestcontainersConfiguration.class)
@SpringBootTest
class DiscoveryTests {

	@Autowired
	DiscoveryService discovery;

	@Autowired
	AutopilotService autopilot;

	@Autowired
	AutoRules rules;

	@Autowired
	MailWatcher mail;

	@Autowired
	JdbcClient jdbc;

	@BeforeEach
	void clean() {
		rule("[\"STAGE\",\"CDI\"]", false, true);
		this.jdbc.sql("DELETE FROM discovery_run").update();
		this.jdbc.sql("DELETE FROM notification").update();
		this.jdbc.sql("DELETE FROM mail_seen").update();
		this.jdbc.sql("DELETE FROM cv_version").update();
		this.jdbc.sql("DELETE FROM offer_match").update();
		this.jdbc.sql("DELETE FROM job_offer").update();
	}

	@org.junit.jupiter.api.AfterEach
	void dropProfile() {
		this.jdbc.sql("DELETE FROM profile").update();
	}

	@Test
	void sourcesAreDataAndARunWithoutAKeyIsSkippedAndTraced() {
		assertThat(this.discovery.sources()).extracting(DiscoveryService.SourceView::kind).contains("LBA", "EMAIL_ALERTS");
		List<DiscoveryService.Run> runs = this.discovery.runAll();
		assertThat(runs).hasSize(2);
		assertThat(runs).allMatch(r -> r.status().equals("SKIPPED"));
		assertThat(runs.get(0).message()).contains("ACIP_LBA_TOKEN");
		assertThat(runs.get(1).message()).contains("ATS renseigné");
		assertThat(this.jdbc.sql("SELECT count(*) FROM company WHERE cac40").query(Long.class).single()).isEqualTo(40);
		assertThat(this.discovery.sources().get(0).lastStatus()).isEqualTo("SKIPPED");
	}

	private void rule(String contracts, boolean cac40, boolean all) {
		this.jdbc.sql("UPDATE auto_rule SET contracts = CAST(:c AS jsonb), cac40 = :cac40, all_companies = :all WHERE is_default")
			.param("c", contracts)
			.param("cac40", cac40)
			.param("all", all)
			.update();
	}

	@Test
	void aRuleWithoutCompaniesFollowsTheCac40() {
		AutoRules.Rule saved = this.rules.save(null, new AutoRules.Rule(null, "Printemps", false, false,
				java.time.LocalDate.of(2027, 3, 1), null, List.of(dev.acip.offers.domain.ContractKind.STAGE), false, false, List.of()));
		this.rules.delete(saved.id());
		assertThat(saved.cac40()).isTrue();
		assertThat(saved.allCompanies()).isFalse();
	}

	@Test
	void autopilotOnlyWritesForTheContractsAndCompaniesOfTheRule() {
		this.jdbc.sql("INSERT INTO profile (id, data, version) VALUES (1, '{}', 1) ON CONFLICT DO NOTHING").update();
		UUID elsewhere = offer("HAUTE", 90);
		UUID followed = offer("BASSE", 10);
		this.jdbc.sql("UPDATE job_offer SET company = (SELECT name FROM company WHERE cac40 ORDER BY name LIMIT 1) || ' France', title = 'Stage - Analyste' WHERE id = :id")
			.param("id", followed)
			.update();
		assertThat(this.autopilot.next()).as("toutes les entreprises : le stage d'abord").contains(followed);
		rule("[\"STAGE\",\"CDI\"]", true, false);
		assertThat(this.autopilot.next()).as("CAC 40 seulement").contains(followed);
		rule("[\"ALTERNANCE\"]", true, false);
		assertThat(this.autopilot.next()).as("aucun contrat voulu").isEmpty();
		rule("[\"CDI\"]", false, true);
		assertThat(this.autopilot.next()).contains(elsewhere);
	}

	@Test
	void autopilotPicksTheBestRelevantOfferWithoutADossier() {
		this.jdbc.sql("INSERT INTO profile (id, data, version) VALUES (1, '{}', 1) ON CONFLICT DO NOTHING").update();
		UUID low = offer("BASSE", 30);
		UUID good = offer("MOYENNE", 60);
		UUID best = offer("HAUTE", 80);
		assertThat(this.autopilot.next()).contains(best);
		this.jdbc.sql("""
				INSERT INTO cv_version (id, offer_id, version, status, profile_version) VALUES (:id, :offer, 1, 'READY', 1)""")
			.param("id", UUID.randomUUID())
			.param("offer", best)
			.update();
		assertThat(this.autopilot.next()).contains(good);
		this.jdbc.sql("""
				INSERT INTO cv_version (id, offer_id, version, status, profile_version) VALUES (:id, :offer, 1, 'READY', 1)""")
			.param("id", UUID.randomUUID())
			.param("offer", good)
			.update();
		assertThat(this.autopilot.next()).as("chaque offre analysée reçoit son CV").contains(low);
		UUID internship = offer("BASSE", 10);
		this.jdbc.sql("UPDATE job_offer SET title = 'Stage - Développeur' WHERE id = :id").param("id", internship).update();
		assertThat(this.autopilot.next()).as("stages et alternances d'abord").contains(internship);
		this.jdbc.sql("UPDATE job_offer SET analysis = '{\"missions\":[],\"requirements\":[]}' WHERE id = :id")
			.param("id", internship)
			.update();
		assertThat(this.autopilot.next()).as("une page sans annonce est ignorée").contains(low);
		this.jdbc.sql("UPDATE cv_version SET status = 'GENERATING'").update();
		assertThat(this.autopilot.next()).as("un dossier à la fois").isEmpty();
	}

	@Test
	void anInterviewEmailNotifiesOnceAndAnAlertFromAForbiddenSiteAsksForManualImport() {
		this.mail.handle("<1@exemple>", new MailAlerts.Mail("rh@exemple-sa.fr", "Convocation à un entretien", "Bonjour", null), Set.of());
		this.mail.handle("<1@exemple>", new MailAlerts.Mail("rh@exemple-sa.fr", "Convocation à un entretien", "Bonjour", null), Set.of());
		this.mail.handle("<2@exemple>", new MailAlerts.Mail("alert@linkedin.com", "Nouvelles offres pour vous", null,
				"<a href=\"https://www.linkedin.com/jobs/view/123/\">Offre</a>"), Set.of());
		assertThat(this.jdbc.sql("SELECT count(*) FROM notification WHERE type = 'INTERVIEW'").query(Long.class).single()).isEqualTo(1);
		assertThat(this.jdbc.sql("SELECT body FROM notification WHERE type = 'MANUAL_OFFER'").query(String.class).single())
			.contains("linkedin.com");
		assertThat(this.jdbc.sql("SELECT count(*) FROM job_offer").query(Long.class).single()).as("LinkedIn jamais lu").isZero();
	}

	private UUID offer(String priority, int fit) {
		UUID id = UUID.randomUUID();
		this.jdbc.sql("""
				INSERT INTO job_offer (id, source, raw_text, text_sha256, status, analysis) VALUES (:id, 'TEXT', 'x', :sha, 'ANALYZED', '{}')""")
			.param("id", id)
			.param("sha", id.toString())
			.update();
		this.jdbc.sql("""
				INSERT INTO offer_match (offer_id, profile_version, analysis_task_id, status, fit, priority)
				VALUES (:id, 1, :task, 'DONE', :fit, :priority)""")
			.param("id", id)
			.param("task", UUID.randomUUID())
			.param("fit", fit)
			.param("priority", priority)
			.update();
		return id;
	}
}
