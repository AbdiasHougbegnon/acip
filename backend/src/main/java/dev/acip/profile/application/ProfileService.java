package dev.acip.profile.application;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import dev.acip.profile.domain.ProfileData;
import dev.acip.profile.domain.ProfileData.Certification;
import dev.acip.profile.domain.ProfileData.Education;
import dev.acip.profile.domain.ProfileData.Experience;
import dev.acip.profile.domain.ProfileData.Language;
import dev.acip.profile.domain.ProfileData.Origin;
import dev.acip.profile.domain.ProfileData.Project;
import dev.acip.profile.domain.ProfileData.Skill;
import dev.acip.profile.infrastructure.JdbcProfileStore;
import tools.jackson.databind.json.JsonMapper;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Lecture et enregistrement du profil, et contrôles « À compléter » calculés à la volée. */
@Service
public class ProfileService {

	private static final Pattern PLACEHOLDER = Pattern
		.compile("\\bnon\\s+(?:spécifié|précisé|renseigné|détaillé|mentionné|indiqué)", Pattern.CASE_INSENSITIVE);

	private final JdbcProfileStore store;

	private final JsonMapper json;

	public ProfileService(JdbcProfileStore store, JsonMapper json) {
		this.store = store;
		this.json = json;
	}

	public record VersionedProfile(ProfileData data, int version, List<Check> checks) {
	}

	/** Une information manquante, détectée par une règle explicite. key est stable d'un appel à l'autre. */
	public record Check(String key, String section, String message) {
	}

	public VersionedProfile get() {
		return this.store.findProfile()
			.map(stored -> withChecks(this.json.readValue(stored.dataJson(), ProfileData.class).normalized(),
					stored.version()))
			.orElseGet(() -> withChecks(ProfileData.empty(), 0));
	}

	@Transactional
	public VersionedProfile save(ProfileData data, int expectedVersion) {
		ProfileData prepared = prepare(data, Origin.user());
		int version = this.store.saveProfile(this.json.writeValueAsString(prepared), expectedVersion);
		if (version < 0) {
			throw new ProfileExceptions.VersionConflict();
		}
		return withChecks(prepared, version);
	}

	/**
	 * Complète un profil reçu : identifiant pour chaque élément qui n'en a pas, origine par défaut, preuves
	 * de compétences limitées aux éléments existants. Sert aussi aux brouillons issus d'un document.
	 */
	public static ProfileData prepare(ProfileData raw, Origin defaultOrigin) {
		ProfileData data = raw.normalized();
		Function<String, String> id = value -> (value == null || value.isBlank()) ? UUID.randomUUID().toString() : value;
		Function<Origin, Origin> origin = value -> value == null ? defaultOrigin : value;
		List<Education> education = data.education()
			.stream()
			.map(e -> new Education(id.apply(e.id()), e.school(), e.program(), e.degree(), e.degreeLevel(),
					e.specialty(), e.startDate(), e.endDate(), e.current(), origin.apply(e.origin())))
			.toList();
		List<Certification> certifications = data.certifications()
			.stream()
			.map(c -> new Certification(id.apply(c.id()), c.name(), c.issuer(), c.date(), origin.apply(c.origin())))
			.toList();
		List<Experience> experiences = data.experiences()
			.stream()
			.map(e -> new Experience(id.apply(e.id()), e.company(), e.title(), e.contractType(), e.startDate(),
					e.endDate(), e.location(), list(e.missions()), list(e.achievements()), list(e.technologies()),
					origin.apply(e.origin())))
			.toList();
		List<Project> projects = data.projects()
			.stream()
			.map(p -> new Project(id.apply(p.id()), p.name(), p.description(), list(p.technologies()), p.role(),
					p.results(), p.url(), origin.apply(p.origin())))
			.toList();
		Set<String> evidenceIds = Stream
			.of(education.stream().map(Education::id), certifications.stream().map(Certification::id),
					experiences.stream().map(Experience::id), projects.stream().map(Project::id))
			.flatMap(Function.identity())
			.collect(Collectors.toSet());
		List<Skill> skills = data.skills()
			.stream()
			.map(s -> new Skill(id.apply(s.id()), s.name(), s.category(), s.level(),
					list(s.evidence()).stream().filter(evidenceIds::contains).distinct().toList(),
					origin.apply(s.origin())))
			.toList();
		List<Language> languages = data.languages()
			.stream()
			.map(l -> new Language(id.apply(l.id()), l.name(), l.level(), origin.apply(l.origin())))
			.toList();
		ProfileData.Preferences prefs = data.preferences();
		ProfileData.Preferences preferences = new ProfileData.Preferences(prefs.rhythm(), prefs.startDate(),
				prefs.durationMonths(), list(prefs.locations()), prefs.remote());
		return new ProfileData(data.identity(), education, certifications, experiences, projects, skills, languages,
				preferences);
	}

	/** Règles explicites : ce qui manque pour produire un CV et une candidature fiables. */
	public static List<Check> checks(ProfileData data) {
		List<Check> checks = new ArrayList<>();
		ProfileData.Identity identity = data.identity();
		if (blank(identity.firstName()) || blank(identity.lastName())) {
			checks.add(new Check("identity:name", "identity", "Indique ton prénom et ton nom."));
		}
		if (blank(identity.email())) {
			checks.add(new Check("identity:email", "identity", "Indique ton adresse e-mail."));
		}
		if (blank(identity.phone())) {
			checks.add(new Check("identity:phone", "identity", "Indique ton numéro de téléphone."));
		}
		if (data.education().isEmpty()) {
			checks.add(new Check("education:none", "education", "Ajoute ta formation en cours."));
		}
		for (Education e : data.education()) {
			String name = firstNonBlank(e.degree(), e.program(), e.school(), "une formation");
			if (blank(e.degreeLevel())) {
				checks.add(new Check("education:" + e.id() + ":level", "education",
						"Précise le niveau de diplôme de « %s » (ex. Bac+5).".formatted(name)));
			}
			if (blank(e.startDate())) {
				checks.add(new Check("education:" + e.id() + ":dates", "education",
						"Précise les dates de « %s ».".formatted(name)));
			}
		}
		for (Experience e : data.experiences()) {
			String name = firstNonBlank(e.company(), "une expérience");
			if (blank(e.startDate())) {
				checks.add(new Check("experience:" + e.id() + ":dates", "experiences",
						"Précise les dates de ton expérience chez %s.".formatted(name)));
			}
			if (blank(e.title())) {
				checks.add(new Check("experience:" + e.id() + ":title", "experiences",
						"Indique ton poste chez %s : sans lui, le CV l'invente.".formatted(name)));
			}
			if (e.missions().stream().allMatch(ProfileService::placeholder)) {
				checks.add(new Check("experience:" + e.id() + ":missions", "experiences",
						"Décris au moins une mission chez %s.".formatted(name)));
			}
		}
		Set<String> languages = data.languages().stream().map(l -> l.name()).filter(n -> n != null)
			.map(n -> n.strip().toLowerCase(Locale.ROOT)).collect(Collectors.toSet());
		if (data.skills().stream().map(s -> s.name() == null ? "" : s.name().strip().toLowerCase(Locale.ROOT))
			.allMatch(languages::contains)) {
			checks.add(new Check("skills:none", "skills", "Ajoute tes compétences."));
		}
		ProfileData.Preferences prefs = data.preferences();
		if (blank(prefs.rhythm())) {
			checks.add(new Check("preferences:rhythm", "preferences",
					"Si tu cherches une alternance, indique le rythme voulu (ex. 3 semaines en entreprise, 1 semaine à l'école)."));
		}
		if (blank(prefs.startDate())) {
			checks.add(new Check("preferences:start", "preferences", "Indique ta date de début souhaitée."));
		}
		return checks;
	}

	private VersionedProfile withChecks(ProfileData data, int version) {
		return new VersionedProfile(data, version, checks(data));
	}

	private static <T> List<T> list(List<T> values) {
		return values == null ? List.of() : values;
	}

	/** « Missions non spécifiées dans le document », écrit par l'extraction, n'est pas une mission. */
	private static boolean placeholder(String mission) {
		return blank(mission) || PLACEHOLDER.matcher(mission).find();
	}

	private static boolean blank(String value) {
		return value == null || value.isBlank();
	}

	private static String firstNonBlank(String... values) {
		for (String value : values) {
			if (!blank(value)) {
				return value;
			}
		}
		return "";
	}
}
