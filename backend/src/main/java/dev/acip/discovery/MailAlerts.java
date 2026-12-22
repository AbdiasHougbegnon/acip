package dev.acip.discovery;

import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Lecture des e-mails reçus, sans réseau : est-ce une alerte d'offres, une réponse de recruteur, une convocation ?
 * Quels liens d'offres contient-elle ? Règles explicites et testées ; le contenu d'un e-mail est une donnée, jamais
 * une instruction pour un agent.
 */
public final class MailAlerts {

	public enum Kind {
		JOB_ALERT, INTERVIEW, RESPONSE, OTHER
	}

	public record Mail(String from, String subject, String text, String html) {
	}

	/** Expéditeurs d'alertes connus (domaine) : complétés par la configuration de la source. */
	static final Set<String> ALERT_DOMAINS = Set.of("indeed.com", "indeed.fr", "linkedin.com", "hellowork.com",
			"welcometothejungle.com", "apec.fr", "francetravail.fr", "pole-emploi.fr", "jobteaser.com", "labonnealternance.apprentissage.beta.gouv.fr",
			"meteojob.com", "monster.fr", "cadremploi.fr", "glassdoor.com", "glassdoor.fr", "studentjob.fr", "iquesta.com",
			"letudiant.fr", "alternance.emploi.gouv.fr", "jobijoba.com");

	private static final Pattern INTERVIEW = Pattern.compile(
			"\\b(entretien|convocation|rendez-vous|interview|visio|échange téléphonique|disponibilités)\\b",
			Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);

	/** Mots qui suffisent seuls ; les autres (« rendez-vous »…) demandent un contexte de recrutement. */
	private static final Pattern STRONG_INTERVIEW = Pattern.compile("\\b(entretien|interview)\\b",
			Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);

	private static final Pattern HIRING_CONTEXT = Pattern.compile(
			"\\b(candidatures?|recrut\\w*|poste|alternance|stage|application|embauche)\\b",
			Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);

	/** L'objet annonce des offres (et non la création ou la gestion d'une alerte). */
	private static final Pattern ANNOUNCES_OFFERS = Pattern.compile(
			"(nouvelle(s|\\(s\\))? offre|proposent? des offres|new jobs?\\b)", Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);

	private static final Pattern RESPONSE = Pattern.compile(
			"\\b(votre candidature|your application|suite à votre candidature|nous avons bien reçu|retenu|pas été retenue|regret)\\b",
			Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);

	private static final Pattern ALERT = Pattern.compile(
			"\\b(alerte|nouvelles? offres?|offres? (d'emploi|qui pourrai|correspondant)|jobs? for you|new jobs?|recommandées?)\\b",
			Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);

	private static final Pattern LINK = Pattern.compile("https?://[^\\s\"'<>()]+", Pattern.CASE_INSENSITIVE);

	/** Fragments d'URL qui désignent une offre (et non une désinscription, un logo, un profil). */
	private static final Pattern OFFER_PATH = Pattern.compile(
			"(/(emplois?|offres?|jobs?|viewjob|rc/clk|pagead/clk|annonces?|alternances?|offres?-d?-?emplois?|carrieres?/offres?)[/?=_.-])|(jk=)|(/jobs/view/)",
			Pattern.CASE_INSENSITIVE);

	private static final Pattern NOT_OFFER = Pattern.compile(
			"(unsubscribe|desinscri|désinscri|preferences|settings|privacy|confidentialit|logo|\\.png|\\.jpg|\\.gif|/legal|cgu|mailto:"
					+ "|toutes-(les-)?offres|/emplois?-carrieres?/?([?#]|$)|/(recherche|search|search-results|alerts?|alertes?|collections)([/.?]|$))",
			Pattern.CASE_INSENSITIVE);

	/** Partie assez longue d'un lien de suivi pour contenir l'adresse finale encodée (base64). */
	private static final Pattern TOKEN = Pattern.compile("[A-Za-z0-9_-]{40,}");

	private static final Pattern EMBEDDED_URL = Pattern.compile("https?://[\\x21-\\x7E&&[^\"'<>\\\\]]+");

	private static final Pattern LINKEDIN_JOB = Pattern.compile("/jobs/view/(?:[^/?]*-)?(\\d{6,})");

	private static final Pattern INDEED_JOB = Pattern.compile("[?&]jk=([0-9a-fA-F]+)");

	private MailAlerts() {
	}

	public static Kind classify(Mail mail, Set<String> extraAlertDomains) {
		String domain = domain(mail.from());
		String subject = mail.subject() == null ? "" : mail.subject();
		boolean fromAlertSite = isAlertDomain(domain, extraAlertDomains);
		if (fromAlertSite && (ALERT.matcher(subject).find() || !offerLinks(mail).isEmpty())) {
			return Kind.JOB_ALERT;
		}
		String body = subject + "\n" + (mail.text() == null ? "" : mail.text());
		if (!fromAlertSite && INTERVIEW.matcher(subject).find()
				&& (STRONG_INTERVIEW.matcher(subject).find() || HIRING_CONTEXT.matcher(body).find())) {
			return Kind.INTERVIEW;
		}
		if (!fromAlertSite && RESPONSE.matcher(body).find()) {
			return INTERVIEW.matcher(body).find() ? Kind.INTERVIEW : Kind.RESPONSE;
		}
		return Kind.OTHER;
	}

	static boolean isAlertDomain(String domain, Set<String> extra) {
		for (String d : union(ALERT_DOMAINS, extra)) {
			if (domain.equals(d) || domain.endsWith("." + d)) {
				return true;
			}
		}
		return false;
	}

	/** Liens d'offres d'une alerte, sans doublon, dans l'ordre du message. */
	public static List<String> offerLinks(Mail mail) {
		Set<String> links = new LinkedHashSet<>();
		String source = (mail.html() == null ? "" : mail.html().replace("&amp;", "&")) + "\n" + (mail.text() == null ? "" : mail.text());
		Matcher m = LINK.matcher(source);
		while (m.find()) {
			String url = canonical(destination(m.group().replaceAll("[.,;]+$", "")));
			if (OFFER_PATH.matcher(url).find() && !NOT_OFFER.matcher(url).find()) {
				links.add(url);
			}
		}
		return new ArrayList<>(links);
	}

	/** L'alerte annonce-t-elle des offres ? Sert à prévenir l'utilisateur quand aucun lien n'a pu être lu. */
	static boolean announcesOffers(Mail mail) {
		return mail.subject() != null && ANNOUNCES_OFFERS.matcher(mail.subject()).find();
	}

	/**
	 * Adresse finale d'un lien de suivi (« emails.site.com/clic/… ») quand elle est encodée dans le lien : elle est lue
	 * ici, sans requête vers le serveur de suivi. Sinon, le lien tel quel.
	 */
	static String destination(String url) {
		Matcher token = TOKEN.matcher(url);
		while (token.find()) {
			try {
				String decoded = new String(Base64.getUrlDecoder().decode(token.group()), StandardCharsets.ISO_8859_1);
				Matcher embedded = EMBEDDED_URL.matcher(decoded);
				if (embedded.find()) {
					return embedded.group();
				}
			}
			catch (IllegalArgumentException ex) {
				// Ce morceau n'est pas du base64 : on essaie le suivant.
			}
		}
		return url;
	}

	/** Même offre, même adresse : sans paramètres de suivi, et sous la forme publique chez LinkedIn et Indeed. */
	static String canonical(String url) {
		String host = host(url);
		if (host.equals("linkedin.com") || host.endsWith(".linkedin.com")) {
			Matcher job = LINKEDIN_JOB.matcher(url);
			return job.find() ? "https://www.linkedin.com/jobs/view/" + job.group(1) + "/" : url;
		}
		if (host.matches("(.+\\.)?indeed\\.(com|fr)")) {
			Matcher job = INDEED_JOB.matcher(url);
			return job.find() ? "https://" + host + "/viewjob?jk=" + job.group(1) : url;
		}
		return url.replaceAll("(?<=[?&])utm_[a-z]+=[^&#]*&?", "").replaceAll("[?&]$", "");
	}

	public static String domain(String from) {
		if (from == null) {
			return "";
		}
		Matcher m = Pattern.compile("@([A-Za-z0-9.-]+)").matcher(from);
		return m.find() ? m.group(1).toLowerCase(Locale.ROOT) : "";
	}

	static String host(String url) {
		try {
			String h = URI.create(url).getHost();
			return h == null ? "" : h.toLowerCase(Locale.ROOT);
		}
		catch (IllegalArgumentException ex) {
			return "";
		}
	}

	private static Set<String> union(Set<String> a, Set<String> b) {
		Set<String> all = new LinkedHashSet<>(a);
		if (b != null) {
			b.forEach(x -> all.add(x.toLowerCase(Locale.ROOT).strip()));
		}
		return all;
	}
}
