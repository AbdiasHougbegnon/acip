package dev.acip.discovery;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Date;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Properties;
import java.util.Set;
import java.util.UUID;

import dev.acip.discovery.MailAlerts.Kind;
import dev.acip.discovery.MailAlerts.Mail;
import dev.acip.notifications.NotificationService;
import dev.acip.offers.application.InvalidOfferException;
import dev.acip.offers.application.OfferService;
import jakarta.mail.Folder;
import jakarta.mail.Message;
import jakarta.mail.MessagingException;
import jakarta.mail.Multipart;
import jakarta.mail.Part;
import jakarta.mail.Session;
import jakarta.mail.Store;
import jakarta.mail.internet.MimeMessage;
import jakarta.mail.search.ComparisonTerm;
import jakarta.mail.search.ReceivedDateTerm;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

/**
 * Lit la boîte de réception (IMAP, en lecture seule) toutes les deux minutes : chaque alerte d'offres est traitée
 * dès son arrivée, chaque réponse de recruteur ou convocation déclenche une notification.
 *
 * <p>Les identifiants restent dans {@code .env} (mot de passe d'application) et ne passent jamais par un agent.
 * Les sites dont les conditions interdisent la lecture automatique (LinkedIn, Indeed, Glassdoor) ne sont pas
 * ouverts : l'offre est signalée pour que l'utilisateur en colle le texte. Sans configuration, rien ne tourne.
 */
@Service
public class MailWatcher {

	private static final Logger log = LoggerFactory.getLogger(MailWatcher.class);

	static final UUID SOURCE_ID = UUID.fromString("a1c1b000-0000-4000-8000-000000000002");

	private static final int MAX_LINKS_PER_MAIL = 30;

	private final JdbcClient jdbc;

	private final OfferService offers;

	private final NotificationService notifications;

	private final DiscoveryService discovery;

	private final String host;

	private final int port;

	private final String user;

	private final String password;

	private final String folder;

	/** « imaps » (chiffré, par défaut) ; « imap » seulement pour le serveur de test des critères d'acceptation. */
	private final String protocol;

	public MailWatcher(JdbcClient jdbc, OfferService offers, NotificationService notifications, DiscoveryService discovery,
			@Value("${acip.imap.host:}") String host, @Value("${acip.imap.port:993}") int port,
			@Value("${acip.imap.user:}") String user, @Value("${acip.imap.password:}") String password,
			@Value("${acip.imap.folder:INBOX}") String folder, @Value("${acip.imap.ssl:true}") boolean ssl) {
		this.protocol = ssl ? "imaps" : "imap";
		this.jdbc = jdbc;
		this.offers = offers;
		this.notifications = notifications;
		this.discovery = discovery;
		this.host = host;
		this.port = port;
		this.user = user;
		this.password = password;
		this.folder = folder;
	}

	public boolean configured() {
		return !this.host.isBlank() && !this.user.isBlank() && !this.password.isBlank();
	}

	@Scheduled(fixedDelayString = "${acip.imap.interval:2m}", initialDelayString = "${acip.imap.initial-delay:30s}")
	public void poll() {
		var source = this.discovery.sources().stream().filter(s -> s.id().equals(SOURCE_ID)).findFirst().orElse(null);
		if (source == null || !source.enabled() || !configured()) {
			return;
		}
		List<Mail> mails = new ArrayList<>();
		List<String> ids = new ArrayList<>();
		Properties props = new Properties();
		props.put("mail.store.protocol", this.protocol);
		props.put("mail." + this.protocol + ".ssl.checkserveridentity", "true");
		props.put("mail." + this.protocol + ".connectiontimeout", "15000");
		props.put("mail." + this.protocol + ".timeout", "30000");
		try (Store store = Session.getInstance(props).getStore(this.protocol)) {
			store.connect(this.host, this.port, this.user, this.password);
			Folder inbox = store.getFolder(this.folder);
			inbox.open(Folder.READ_ONLY);
			int days = source.config().path("lookbackDays").asInt(3);
			Date since = Date.from(Instant.now().minus(days, ChronoUnit.DAYS));
			for (Message message : inbox.search(new ReceivedDateTerm(ComparisonTerm.GE, since))) {
				String id = message instanceof MimeMessage mime && mime.getMessageID() != null ? mime.getMessageID()
						: message.getFrom() + "|" + message.getSentDate() + "|" + message.getSubject();
				if (seen(id)) {
					continue;
				}
				String[] text = new String[2];
				collect(message, text);
				mails.add(new Mail(message.getFrom() == null || message.getFrom().length == 0 ? "" : message.getFrom()[0].toString(),
						message.getSubject(), text[0], text[1]));
				ids.add(id);
			}
			inbox.close(false);
		}
		catch (MessagingException | java.io.IOException ex) {
			log.warn("Lecture de la boîte e-mail impossible : {}", ex.getMessage());
			this.jdbc.sql("UPDATE discovery_source SET last_run_at = now(), last_status = 'FAILED', last_error = :e WHERE id = :id")
				.param("e", ex.getMessage())
				.param("id", SOURCE_ID)
				.update();
			return;
		}
		Set<String> extra = new LinkedHashSet<>();
		source.config().path("extraAlertDomains").forEach(d -> extra.add(d.asString("")));
		int created = 0;
		for (int i = 0; i < mails.size(); i++) {
			created += handle(ids.get(i), mails.get(i), extra);
		}
		this.jdbc.sql("UPDATE discovery_source SET last_run_at = now(), last_status = 'DONE', last_error = NULL WHERE id = :id")
			.param("id", SOURCE_ID)
			.update();
		if (!mails.isEmpty()) {
			this.jdbc.sql("""
					INSERT INTO discovery_run (id, source_id, status, finished_at, found, created, message)
					VALUES (:id, :source, 'DONE', now(), :found, :created, :msg)""")
				.param("id", UUID.randomUUID())
				.param("source", SOURCE_ID)
				.param("found", mails.size())
				.param("created", created)
				.param("msg", mails.size() + " e-mail(s) lu(s)")
				.update();
		}
	}

	/** Traite un e-mail ; renvoie le nombre d'offres créées. Le message est retenu comme traité dans tous les cas. */
	int handle(String messageId, Mail mail, Set<String> extraAlertDomains) {
		Kind kind = MailAlerts.classify(mail, extraAlertDomains);
		this.jdbc.sql("INSERT INTO mail_seen (message_id, kind, subject) VALUES (:id, :kind, :subject) ON CONFLICT DO NOTHING")
			.param("id", messageId)
			.param("kind", kind.name())
			.param("subject", mail.subject())
			.update();
		int created = 0;
		switch (kind) {
			case JOB_ALERT -> {
				List<String> manual = new ArrayList<>();
				List<String> links = MailAlerts.offerLinks(mail);
				if (links.isEmpty() && MailAlerts.announcesOffers(mail)) {
					this.notifications.notify("MANUAL_OFFER", "Alerte à ouvrir toi-même : " + mail.subject(),
							"Cet e-mail annonce des offres, mais aucun de ses liens n'a pu être reconnu. Ouvre-le, puis colle"
									+ " l'adresse ou le texte des offres qui t'intéressent dans l'onglet Offres.",
							"/offres", "mail-manual-" + messageId);
				}
				for (String link : links.stream().limit(MAX_LINKS_PER_MAIL).toList()) {
					try {
						if (this.offers.fromUrl(link, false).created()) {
							created++;
						}
					}
					catch (InvalidOfferException ex) {
						manual.add(MailAlerts.host(link));
					}
					catch (RuntimeException ex) {
						log.info("Offre de l'alerte non importée ({}) : {}", link, ex.getMessage());
					}
				}
				if (created > 0) {
					this.notifications.notify("NEW_OFFERS", created + " offre(s) importée(s) depuis une alerte",
							"Alerte : " + mail.subject(), "/offres", "mail-offers-" + messageId);
				}
				if (!manual.isEmpty()) {
					this.notifications.notify("MANUAL_OFFER", "Alerte à ouvrir toi-même : " + mail.subject(),
							"Ces sites n'ont pas pu être lus automatiquement (" + String.join(", ", new LinkedHashSet<>(manual))
									+ ") : ouvre l'alerte, puis colle le texte de l'offre dans l'onglet Offres.",
							"/offres", "mail-manual-" + messageId);
				}
			}
			case INTERVIEW -> this.notifications.notify("INTERVIEW", "Entretien possible : " + mail.subject(),
					"E-mail de " + mail.from() + ". Mets à jour la candidature concernée (« Entretien obtenu »).",
					"/candidatures", "mail-interview-" + messageId);
			case RESPONSE -> this.notifications.notify("RECRUITER_RESPONSE", "Réponse de recruteur : " + mail.subject(),
					"E-mail de " + mail.from() + ". Mets à jour la candidature concernée.", "/candidatures",
					"mail-response-" + messageId);
			case OTHER -> {
			}
		}
		return created;
	}

	private boolean seen(String messageId) {
		return this.jdbc.sql("SELECT count(*) FROM mail_seen WHERE message_id = :id").param("id", messageId).query(Long.class).single() > 0;
	}

	/** Texte brut (index 0) et HTML (index 1) d'un message, parties imbriquées comprises. */
	private static void collect(Part part, String[] out) throws MessagingException, java.io.IOException {
		if (part.isMimeType("text/plain") && out[0] == null) {
			out[0] = String.valueOf(part.getContent());
		}
		else if (part.isMimeType("text/html") && out[1] == null) {
			out[1] = String.valueOf(part.getContent());
		}
		else if (part.isMimeType("multipart/*") && part.getContent() instanceof Multipart multi) {
			for (int i = 0; i < multi.getCount(); i++) {
				collect(multi.getBodyPart(i), out);
			}
		}
	}
}
