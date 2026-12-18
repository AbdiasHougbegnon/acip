package dev.acip.offers;

import java.util.List;
import java.util.Map;
import java.util.UUID;

import dev.acip.TestcontainersConfiguration;
import dev.acip.aitasks.application.AiTaskService;
import dev.acip.aitasks.domain.AiTask;
import dev.acip.aitasks.domain.RunMetadata;
import dev.acip.offers.application.OfferService;
import org.junit.jupiter.api.Test;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.simple.JdbcClient;

import static org.assertj.core.api.Assertions.assertThat;

/** Une offre collectée la nuit est analysée puis comparée sans que personne n'ouvre l'interface. */
@Import(TestcontainersConfiguration.class)
@SpringBootTest
class OfferProgressTests {

	@Autowired
	JdbcClient jdbc;

	@Autowired
	OfferService offers;

	@Autowired
	AiTaskService tasks;

	@Autowired
	org.springframework.context.ApplicationContext context;

	@Test
	void analysisAndMatchingAdvanceWithoutTheInterface() throws Exception {
		this.jdbc.sql("DELETE FROM cv_version").update();
		this.jdbc.sql("DELETE FROM offer_match").update();
		this.jdbc.sql("DELETE FROM job_offer").update();
		this.jdbc.sql("DELETE FROM profile").update();
		this.jdbc.sql("INSERT INTO profile (id, data, version) VALUES (1, '{\"skills\":[{\"name\":\"Java\"}]}', 1)").update();
		UUID id = this.offers.fromText(OfferApiTests.OFFER + " " + UUID.randomUUID()).offer().id();
		AiTask analysis = this.tasks.lease("w", List.of("offer.analyze")).orElseThrow();
		this.tasks.complete(analysis.id(), analysis.leaseToken(),
				Map.of("analysis", Map.of("title", "Développeur Java", "contractType", "ALTERNANCE")),
				new RunMetadata("qwen3.5:4b", null, "offer-analyze.v1", null, 1000L, null, null));

		Object progress = this.context.getBean(Class.forName("dev.acip.offers.application.OfferProgress"));
		var advance = progress.getClass().getDeclaredMethod("advance");
		advance.setAccessible(true);
		advance.invoke(progress);

		assertThat(this.jdbc.sql("SELECT status FROM job_offer WHERE id = :id").param("id", id).query(String.class).single())
			.isEqualTo("ANALYZED");
		assertThat(this.tasks.lease("w", List.of("match.compute"))).as("comparaison lancée seule").isPresent();
		this.jdbc.sql("DELETE FROM profile").update();
	}
}
