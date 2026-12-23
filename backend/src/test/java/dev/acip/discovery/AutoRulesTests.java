package dev.acip.discovery;

import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

import dev.acip.discovery.AutoRules.Rule;
import dev.acip.offers.domain.ContractKind;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class AutoRulesTests {

	private static final LocalDate MARCH = LocalDate.of(2027, 3, 15);

	private static Rule rule(String name, boolean isDefault, LocalDate start, LocalDate end, ContractKind... contracts) {
		return new Rule(UUID.randomUUID(), name, isDefault, true, start, end, List.of(contracts), true, false,
				List.of("Exemple Conseil"));
	}

	@Test
	void aPeriodReplacesTheDefaultRuleWhileItLasts() {
		Rule byDefault = rule("Par défaut", true, null, null, ContractKind.STAGE);
		Rule spring = rule("Printemps", false, LocalDate.of(2027, 3, 1), LocalDate.of(2027, 3, 15), ContractKind.ALTERNANCE);
		List<Rule> all = List.of(byDefault, spring);
		assertThat(AutoRules.activeRules(all, MARCH)).containsExactly(spring);
		assertThat(AutoRules.activeRules(all, MARCH.plusDays(1))).containsExactly(byDefault);
	}

	@Test
	void contractsAndCompaniesAreBothRequired() {
		Rule r = rule("Règle", true, null, null, ContractKind.STAGE, ContractKind.CDI);
		List<String> index = List.of("Exemple Un", "L'Exemple Deux Groupe");
		assertThat(r.allows(ContractKind.STAGE, "EXEMPLE UN en France", index)).isTrue();
		assertThat(r.allows(ContractKind.EMPLOI, "L’Exemple Deux", index)).as("contrat non précisé : comme un CDI").isTrue();
		assertThat(r.allows(ContractKind.STAGE, "exemple conseil", index)).as("ajoutée à la main").isTrue();
		assertThat(r.allows(ContractKind.ALTERNANCE, "Exemple Un", index)).isFalse();
		assertThat(r.allows(ContractKind.STAGE, "Exemple Unique", index)).as("mots entiers").isFalse();
		assertThat(r.allows(ContractKind.STAGE, null, index)).isFalse();
	}

}
