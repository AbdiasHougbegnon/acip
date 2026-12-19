package dev.acip.discovery;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;

import org.junit.jupiter.api.Test;

/** Filtre de lieu des sites carrières : lieux du profil, sinon réglage de la source ; accents et casse ignorés. */
class LocationFilterTests {

	@Test
	void withoutLocationsInTheProfileTheSourceSettingApplies() {
		var anywhere = DiscoveryService.locationPattern(List.of(), ".*");
		assertThat(anywhere.matcher("Lyon, France").find()).isTrue();
		assertThat(anywhere.matcher("").find()).isTrue();
		var parisOnly = DiscoveryService.locationPattern(List.of(), "paris|île-de-france");
		assertThat(parisOnly.matcher(DiscoveryService.foldAccents("Ile-de-France")).find()).isTrue();
		assertThat(parisOnly.matcher("Lyon").find()).isFalse();
	}

	@Test
	void profileLocationsRestrictTheOffersAndIgnoreAccentsAndCase() {
		var pattern = DiscoveryService.locationPattern(List.of("Paris", "Lyon", "Télétravail"), ".*");
		assertThat(pattern.matcher(DiscoveryService.foldAccents("PARIS 8e")).find()).isTrue();
		assertThat(pattern.matcher(DiscoveryService.foldAccents("Lyon (69)")).find()).isTrue();
		assertThat(pattern.matcher(DiscoveryService.foldAccents("Full télétravail")).find()).isTrue();
		assertThat(pattern.matcher(DiscoveryService.foldAccents("Marseille")).find()).isFalse();
	}

	@Test
	void profileLocationsAreTakenLiterallyNotAsAnExpression() {
		var pattern = DiscoveryService.locationPattern(List.of("Aix (13)"), ".*");
		assertThat(pattern.matcher("Aix (13)").find()).isTrue();
		assertThat(pattern.matcher("Aix 13").find()).isFalse();
	}

}
