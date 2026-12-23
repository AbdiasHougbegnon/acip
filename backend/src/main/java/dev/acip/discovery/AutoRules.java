package dev.acip.discovery;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.LocalDate;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;
import java.util.stream.Collectors;

import dev.acip.offers.domain.ContractKind;
import tools.jackson.databind.json.JsonMapper;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Règles de génération automatique : contrats (combinables), entreprises (CAC 40, liste libre ou toutes) et période.
 * Les règles datées actives aujourd'hui remplacent la règle par défaut. Elles ne limitent que l'automatique : un CV
 * reste possible à la main pour n'importe quelle offre.
 */
@Service
public class AutoRules {

	/** Contrats proposés. Une annonce qui ne précise pas le contrat (EMPLOI) suit CDI. */
	private static final List<ContractKind> CHOICES = List.of(ContractKind.STAGE, ContractKind.ALTERNANCE,
			ContractKind.CDI, ContractKind.CDD);

	public record Rule(UUID id, String name, boolean isDefault, boolean enabled, LocalDate startsOn, LocalDate endsOn,
			List<ContractKind> contracts, boolean cac40, boolean allCompanies, List<String> companies) {

		boolean activeOn(LocalDate day) {
			return this.enabled && (this.startsOn == null || !day.isBefore(this.startsOn))
					&& (this.endsOn == null || !day.isAfter(this.endsOn));
		}

		boolean allows(ContractKind contract, String company, List<String> cac40Names) {
			ContractKind wanted = contract == ContractKind.EMPLOI ? ContractKind.CDI : contract;
			return this.contracts.contains(wanted) && (this.allCompanies || sameCompany(company, this.companies)
					|| this.cac40 && sameCompany(company, cac40Names));
		}
	}

	/** Règles qui s'appliquent aujourd'hui, avec la composition du CAC 40 suivie dans l'onglet Sources. */
	public record Active(List<Rule> rules, List<String> cac40Names) {

		public boolean allows(ContractKind contract, String company) {
			return this.rules.stream().anyMatch(r -> r.allows(contract, company, this.cac40Names));
		}
	}

	public static class InvalidRuleException extends RuntimeException {

		InvalidRuleException(String message) {
			super(message);
		}
	}

	private final JdbcClient jdbc;

	private final JsonMapper json;

	public AutoRules(JdbcClient jdbc, JsonMapper json) {
		this.jdbc = jdbc;
		this.json = json;
	}

	public List<Rule> list() {
		return this.jdbc.sql("""
				SELECT id, name, is_default, enabled, starts_on, ends_on, contracts::text AS contracts, cac40, all_companies,
				       companies::text AS companies
				FROM auto_rule ORDER BY is_default DESC, starts_on NULLS FIRST, created_at""")
			.query((rs, i) -> map(rs))
			.list();
	}

	public Active active(LocalDate day) {
		return new Active(activeRules(list(), day),
				this.jdbc.sql("SELECT name FROM company WHERE cac40 AND enabled").query(String.class).list());
	}

	static List<Rule> activeRules(List<Rule> all, LocalDate day) {
		List<Rule> today = all.stream().filter(r -> r.activeOn(day)).toList();
		List<Rule> dated = today.stream().filter(r -> !r.isDefault()).toList();
		return dated.isEmpty() ? today : dated;
	}

	@Transactional
	public Rule save(UUID id, Rule in) {
		boolean isDefault = id != null && find(id).isDefault();
		String name = in.name() == null || in.name().isBlank() ? "Période" : in.name().strip();
		List<ContractKind> contracts = in.contracts() == null ? List.of()
				: CHOICES.stream().filter(in.contracts()::contains).toList();
		List<String> companies = in.companies() == null ? List.of()
				: in.companies().stream().filter(c -> c != null && !c.isBlank()).map(String::strip).distinct().toList();
		if (contracts.isEmpty()) {
			throw new InvalidRuleException("Choisis au moins un contrat. Pour tout arrêter, désactive la règle.");
		}
		// Aucune entreprise précisée : le CAC 40.
		boolean cac40 = in.cac40() || !in.allCompanies() && companies.isEmpty();
		if (!isDefault && in.startsOn() == null && in.endsOn() == null) {
			throw new InvalidRuleException("Une période a besoin d'une date de début ou de fin.");
		}
		if (in.startsOn() != null && in.endsOn() != null && in.endsOn().isBefore(in.startsOn())) {
			throw new InvalidRuleException("La fin de la période est avant son début.");
		}
		UUID key = id == null ? UUID.randomUUID() : id;
		this.jdbc.sql("""
				INSERT INTO auto_rule (id, name, enabled, starts_on, ends_on, contracts, cac40, all_companies, companies)
				VALUES (:id, :name, :enabled, :start, :end, CAST(:contracts AS jsonb), :cac40, :all, CAST(:companies AS jsonb))
				ON CONFLICT (id) DO UPDATE SET name = excluded.name, enabled = excluded.enabled,
				    starts_on = excluded.starts_on, ends_on = excluded.ends_on, contracts = excluded.contracts,
				    cac40 = excluded.cac40, all_companies = excluded.all_companies, companies = excluded.companies""")
			.param("id", key)
			.param("name", name.length() > 80 ? name.substring(0, 80) : name)
			.param("enabled", in.enabled())
			.param("start", isDefault ? null : in.startsOn(), java.sql.Types.DATE)
			.param("end", isDefault ? null : in.endsOn(), java.sql.Types.DATE)
			.param("contracts", this.json.writeValueAsString(contracts))
			.param("cac40", cac40)
			.param("all", in.allCompanies())
			.param("companies", this.json.writeValueAsString(companies))
			.update();
		return find(key);
	}

	public void delete(UUID id) {
		if (find(id).isDefault()) {
			throw new InvalidRuleException("La règle par défaut se désactive, elle ne se supprime pas.");
		}
		this.jdbc.sql("DELETE FROM auto_rule WHERE id = :id").param("id", id).update();
	}

	private Rule find(UUID id) {
		return list().stream()
			.filter(r -> r.id().equals(id))
			.findFirst()
			.orElseThrow(() -> new InvalidRuleException("Règle introuvable."));
	}

	/** « Danone en France » est Danone, « Accord Conseil » n'est pas Accor : le nom suivi doit y figurer en mots entiers. */
	static boolean sameCompany(String offerCompany, List<String> names) {
		String offer = " " + words(offerCompany) + " ";
		return names.stream()
			.map(n -> words(n).replaceAll("\\b(?:groupe|group|sa|se|s a)\\b", "").strip().replaceAll(" +", " "))
			.anyMatch(n -> !n.isEmpty() && offer.contains(" " + n + " "));
	}

	private static String words(String text) {
		return DiscoveryService.foldAccents(text)
			.toLowerCase(java.util.Locale.ROOT)
			.replaceAll("['’]", "")
			.replaceAll("[^\\p{L}\\p{N}]+", " ")
			.strip();
	}

	private Rule map(ResultSet rs) throws SQLException {
		List<ContractKind> contracts = Arrays.stream(this.json.readValue(rs.getString("contracts"), String[].class))
			.map(ContractKind::valueOf)
			.collect(Collectors.toList());
		return new Rule(rs.getObject("id", UUID.class), rs.getString("name"), rs.getBoolean("is_default"),
				rs.getBoolean("enabled"), rs.getObject("starts_on", LocalDate.class), rs.getObject("ends_on", LocalDate.class),
				contracts, rs.getBoolean("cac40"), rs.getBoolean("all_companies"),
				List.of(this.json.readValue(rs.getString("companies"), String[].class)));
	}
}
