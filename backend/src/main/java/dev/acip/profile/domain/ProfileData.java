package dev.acip.profile.domain;

import java.util.List;
import java.util.UUID;

import jakarta.validation.Valid;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

/**
 * Profil du candidat (contrat contracts/profile.v1.schema.json). Les dates sont au format AAAA-MM.
 *
 * <p>Faits verrouillés (jamais réécrits par un agent) : identité, formations, diplômes et niveaux,
 * certifications, noms des entreprises et dates. Compétences et missions sont libres ; un ajout
 * d'agent porte l'origine {@code AGENT} jusqu'à sa confirmation.
 */
public record ProfileData(
		@Valid Identity identity,
		@Valid @Size(max = 30) List<Education> education,
		@Valid @Size(max = 50) List<Certification> certifications,
		@Valid @Size(max = 50) List<Experience> experiences,
		@Valid @Size(max = 50) List<Project> projects,
		@Valid @Size(max = 300) List<Skill> skills,
		@Valid @Size(max = 20) List<Language> languages,
		@Valid Preferences preferences) {

	static final String MONTH = "^\\d{4}-(0[1-9]|1[0-2])$";

	public static ProfileData empty() {
		return new ProfileData(Identity.empty(), List.of(), List.of(), List.of(), List.of(), List.of(), List.of(),
				Preferences.empty());
	}

	/** Remplace les listes absentes par des listes vides : le reste du code n'a jamais à tester null. */
	public ProfileData normalized() {
		return new ProfileData(identity == null ? Identity.empty() : identity, orEmpty(education),
				orEmpty(certifications), orEmpty(experiences), orEmpty(projects), orEmpty(skills), orEmpty(languages),
				preferences == null ? Preferences.empty() : preferences);
	}

	private static <T> List<T> orEmpty(List<T> list) {
		return list == null ? List.of() : List.copyOf(list);
	}

	/** D'où vient un élément : document téléversé, saisie de l'utilisateur, ou ajout d'un agent. */
	public record Origin(@NotBlank @Pattern(regexp = "DOCUMENT|USER|AGENT") String type, UUID documentId) {

		public static Origin user() {
			return new Origin("USER", null);
		}

		public static Origin document(UUID documentId) {
			return new Origin("DOCUMENT", documentId);
		}
	}

	public record Identity(
			@Size(max = 100) String firstName,
			@Size(max = 100) String lastName,
			@Email @Size(max = 200) String email,
			@Size(max = 40) String phone,
			@Size(max = 300) String address,
			@Size(max = 100) String city,
			@Size(max = 10) String postalCode,
			@Size(max = 3) String department,
			@Size(max = 300) String linkedin,
			@Size(max = 300) String github,
			@Size(max = 300) String portfolio) {

		static Identity empty() {
			return new Identity(null, null, null, null, null, null, null, null, null, null, null);
		}
	}

	public record Education(
			String id,
			@Size(max = 200) String school,
			@Size(max = 200) String program,
			@Size(max = 200) String degree,
			@Size(max = 20) String degreeLevel,
			@Size(max = 200) String specialty,
			@Pattern(regexp = MONTH) String startDate,
			@Pattern(regexp = MONTH) String endDate,
			Boolean current,
			@Valid Origin origin) {
	}

	public record Certification(
			String id,
			@Size(max = 200) String name,
			@Size(max = 200) String issuer,
			@Pattern(regexp = MONTH) String date,
			@Valid Origin origin) {
	}

	public record Experience(
			String id,
			@Size(max = 200) String company,
			@Size(max = 200) String title,
			@Pattern(regexp = "STAGE|ALTERNANCE|CDD|CDI|FREELANCE|AUTRE") String contractType,
			@Pattern(regexp = MONTH) String startDate,
			@Pattern(regexp = MONTH) String endDate,
			@Size(max = 200) String location,
			@Size(max = 40) List<@Size(max = 500) String> missions,
			@Size(max = 40) List<@Size(max = 500) String> achievements,
			@Size(max = 60) List<@Size(max = 100) String> technologies,
			@Valid Origin origin) {
	}

	public record Project(
			String id,
			@Size(max = 200) String name,
			@Size(max = 2000) String description,
			@Size(max = 60) List<@Size(max = 100) String> technologies,
			@Size(max = 500) String role,
			@Size(max = 1000) String results,
			@Size(max = 300) String url,
			@Valid Origin origin) {
	}

	public record Skill(
			String id,
			@Size(max = 100) String name,
			@Size(max = 100) String category,
			@Pattern(regexp = "NOTIONS|INTERMEDIAIRE|AVANCE|EXPERT") String level,
			@Size(max = 20) List<String> evidence,
			@Valid Origin origin) {
	}

	public record Language(String id, @Size(max = 60) String name, @Size(max = 40) String level,
			@Valid Origin origin) {
	}

	public record Preferences(
			@Size(max = 200) String rhythm,
			@Pattern(regexp = MONTH) String startDate,
			Integer durationMonths,
			@Size(max = 20) List<@Size(max = 100) String> locations,
			@Pattern(regexp = "PRESENTIEL|HYBRIDE|TELETRAVAIL|INDIFFERENT") String remote) {

		static Preferences empty() {
			return new Preferences(null, null, null, List.of(), null);
		}
	}
}
