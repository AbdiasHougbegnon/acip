package dev.acip.discovery;

import java.net.URI;
import java.util.ArrayList;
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
			"letudiant.fr", "alternance.emploi.gouv.fr");

	private static final Pattern INTERVIEW = Pattern.compile(
			"\\b(entretien|convocation|rendez-vous|interview|visio|échange téléphonique|disponibilités)\\b",
			Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);

	private static final Pattern RESPONSE = Pattern.compile(
			"\\b(votre candidature|your application|suite à votre candidature|nous avons bien reçu|retenu|pas été retenue|regret)\\b",
			Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);

	private static final Pattern ALERT = Pattern.compile(
			"\\b(alerte|nouvelles? offres?|offres? (d'emploi|qui pourrai|correspondant)|jobs? for you|new jobs?|recommandées?)\\b",
			Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);

	private static final Pattern LINK = Pattern.compile("https?://[^\\s\"'<>()]+", Pattern.CASE_INSENSITIVE);

	/** Fragments d'URL qui désignent une offre (et non une désinscription, un logo, un profil). */
	private static final Pattern OFFER_PATH = Pattern.compile(
			"(/(emplois?|offres?|jobs?|viewjob|rc/clk|pagead/clk|annonces?|alternances?|carrieres?/offres?)[/?=_.-])|(jk=)|(/jobs/view/)",
			Pattern.CASE_INSENSITIVE);

	private static final Pattern NOT_OFFER = Pattern.compile(
			"(unsubscribe|desinscri|désinscri|preferences|settings|privacy|confidentialit|logo|\\.png|\\.jpg|\\.gif|/legal|cgu|mailto:)",
			Pattern.CASE_INSENSITIVE);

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
		if (!fromAlertSite && INTERVIEW.matcher(subject).find()) {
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
			String url = m.group().replaceAll("[.,;]+$", "");
			if (OFFER_PATH.matcher(url).find() && !NOT_OFFER.matcher(url).find()) {
				links.add(url);
			}
		}
		return new ArrayList<>(links);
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
