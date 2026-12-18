package dev.acip.notifications;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.mail.SimpleMailMessage;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

/**
 * Notifications dans l'appli et, si l'utilisateur a configuré un serveur SMTP, par e-mail.
 *
 * <p>Une notification est d'abord enregistrée (rien n'est perdu si l'envoi échoue), puis envoyée par une tâche
 * planifiée qui réessaie. Les identifiants de messagerie restent dans la configuration du backend : ils ne passent
 * jamais par un agent ni par un prompt. Une clé de dédoublonnage empêche d'envoyer deux fois le même rappel.
 */
@Service
public class NotificationService {

	private static final Logger log = LoggerFactory.getLogger(NotificationService.class);

	public record Notification(UUID id, String type, String title, String body, String link, Instant createdAt,
			Instant readAt) {
	}

	private final JdbcClient jdbc;

	private final ObjectProvider<JavaMailSender> mail;

	private final String to;

	private final String from;

	private final String appUrl;

	private final String smtpHost;

	public NotificationService(JdbcClient jdbc, ObjectProvider<JavaMailSender> mail,
			@Value("${acip.mail.to:}") String to, @Value("${acip.mail.from:}") String from,
			@Value("${acip.app-url:http://127.0.0.1:5173}") String appUrl,
			@Value("${spring.mail.host:}") String smtpHost) {
		this.smtpHost = smtpHost;
		this.jdbc = jdbc;
		this.mail = mail;
		this.to = to;
		this.from = from;
		this.appUrl = appUrl;
	}

	/** Enregistre une notification ; avec une clé déjà vue, ne fait rien (idempotent). */
	public void notify(String type, String title, String body, String link, String dedupKey) {
		this.jdbc.sql("""
				INSERT INTO notification (id, type, title, body, link, dedup_key)
				VALUES (:id, :type, :title, :body, :link, :key) ON CONFLICT (dedup_key) DO NOTHING""")
			.param("id", UUID.randomUUID())
			.param("type", type)
			.param("title", title)
			.param("body", body == null ? "" : body)
			.param("link", link)
			.param("key", dedupKey)
			.update();
	}

	public List<Notification> list(boolean unreadOnly) {
		return this.jdbc.sql("SELECT id, type, title, body, link, created_at, read_at FROM notification"
				+ (unreadOnly ? " WHERE read_at IS NULL" : "") + " ORDER BY created_at DESC LIMIT 100")
			.query((rs, i) -> new Notification(rs.getObject("id", UUID.class), rs.getString("type"), rs.getString("title"),
					rs.getString("body"), rs.getString("link"), rs.getTimestamp("created_at").toInstant(),
					rs.getTimestamp("read_at") == null ? null : rs.getTimestamp("read_at").toInstant()))
			.list();
	}

	public int unread() {
		return this.jdbc.sql("SELECT count(*) FROM notification WHERE read_at IS NULL").query(Integer.class).single();
	}

	public void markRead(UUID id) {
		this.jdbc.sql("UPDATE notification SET read_at = now() WHERE id = :id AND read_at IS NULL").param("id", id).update();
	}

	public void markAllRead() {
		this.jdbc.sql("UPDATE notification SET read_at = now() WHERE read_at IS NULL").update();
	}

	public boolean emailEnabled() {
		return !this.to.isBlank() && !this.smtpHost.isBlank() && this.mail.getIfAvailable() != null;
	}

	/** Envoie par e-mail les notifications pas encore envoyées (au plus 20 par passage). */
	@Scheduled(fixedDelayString = "${acip.mail.interval-ms:30000}")
	public void sendPending() {
		if (!emailEnabled()) {
			return;
		}
		JavaMailSender sender = this.mail.getObject();
		List<Notification> pending = this.jdbc.sql("""
				SELECT id, type, title, body, link, created_at, read_at FROM notification
				WHERE emailed_at IS NULL AND created_at > now() - interval '1 day' ORDER BY created_at LIMIT 20""")
			.query((rs, i) -> new Notification(rs.getObject("id", UUID.class), rs.getString("type"), rs.getString("title"),
					rs.getString("body"), rs.getString("link"), rs.getTimestamp("created_at").toInstant(), null))
			.list();
		for (Notification n : pending) {
			try {
				SimpleMailMessage message = new SimpleMailMessage();
				message.setTo(this.to);
				if (!this.from.isBlank()) {
					message.setFrom(this.from);
				}
				message.setSubject("[ACIP] " + n.title());
				message.setText(n.body() + (n.link() == null ? "" : "\n\n" + this.appUrl + n.link()));
				sender.send(message);
				this.jdbc.sql("UPDATE notification SET emailed_at = now() WHERE id = :id").param("id", n.id()).update();
			}
			catch (RuntimeException ex) {
				log.warn("E-mail de notification non envoyé, nouvel essai plus tard : {}", ex.getMessage());
				return;
			}
		}
	}
}
