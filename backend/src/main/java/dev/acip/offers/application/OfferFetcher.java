package dev.acip.offers.application;

import java.io.IOException;
import java.io.InputStream;
import java.net.InetAddress;
import java.net.URI;
import java.net.UnknownHostException;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Locale;

import dev.acip.profile.application.UploadReader;
import tools.jackson.databind.json.JsonMapper;

import org.springframework.stereotype.Component;

/**
 * Télécharge une page d'offre publiée, en respectant le site : robots.txt lu et appliqué, une seule requête, pas de
 * contournement de connexion ni de CAPTCHA. Les adresses du réseau local sont refusées (une URL ne peut pas viser
 * le backend ou un autre service de la machine).
 */
@Component
public class OfferFetcher {

	static final String USER_AGENT = "ACIP/0.1 (outil personnel de candidature)";

	private static final int MAX_BYTES = 3 * 1024 * 1024;

	private static final int MAX_REDIRECTS = 3;

	private final HttpClient http = HttpClient.newBuilder()
		.connectTimeout(Duration.ofSeconds(10))
		.followRedirects(HttpClient.Redirect.NEVER)
		.build();

	private final UploadReader reader;

	private final JsonMapper json;

	private final boolean allowRestricted;

	public OfferFetcher(UploadReader reader, JsonMapper json,
			@org.springframework.beans.factory.annotation.Value("${acip.allow-restricted-sites:false}") boolean allowRestricted) {
		this.reader = reader;
		this.json = json;
		this.allowRestricted = allowRestricted;
	}

	/** LinkedIn, Indeed et Glassdoor sont-ils autorisés (réglage de l'utilisateur) ? */
	public boolean allowsRestricted() {
		return this.allowRestricted;
	}

	public URI checkUrl(String rawUrl) {
		return OfferPages.checkUrl(rawUrl, this.allowRestricted);
	}

	public String fetchText(String rawUrl) {
		URI uri = checkUrl(rawUrl);
		for (int hop = 0; hop <= MAX_REDIRECTS; hop++) {
			checkPublicHost(uri.getHost());
			// robots.txt est respecté partout, sauf sur les sites restreints que l'utilisateur a choisi d'autoriser.
			if (!(this.allowRestricted && OfferPages.isRestrictedHost(uri.getHost()))) {
				checkRobots(uri);
			}
			HttpResponse<InputStream> response = get(uri, "text/html,application/xhtml+xml,application/pdf;q=0.9");
			int status = response.statusCode();
			if (status >= 300 && status < 400) {
				String location = response.headers().firstValue("Location").orElseThrow(
						() -> new InvalidOfferException("Redirection sans destination."));
				close(response);
				uri = checkUrl(uri.resolve(location).toString());
				continue;
			}
			if (status != 200) {
				close(response);
				throw new InvalidOfferException("La page a répondu « %d » : copie le texte de l'offre.".formatted(status));
			}
			byte[] body = readLimited(response);
			String type = response.headers().firstValue("Content-Type").orElse("").toLowerCase(Locale.ROOT);
			// LinkedIn, Indeed et Glassdoor renvoient souvent une page de connexion avec le code 200 : sans les données
			// d'une annonce, ce n'est pas une offre.
			if (!type.contains("pdf") && OfferPages.isRestrictedHost(uri.getHost())
					&& !OfferPages.hasJobPosting(new String(body, charset(type)), this.json)) {
				throw new InvalidOfferException("Le site a affiché une page sans annonce (connexion ?) : copie le texte de l'offre.");
			}
			String text = type.contains("pdf") ? this.reader.readText(UploadReader.FileType.PDF, body)
					: OfferPages.extractText(new String(body, charset(type)), uri.toString(), this.json);
			return text;
		}
		throw new InvalidOfferException("Trop de redirections.");
	}

	private void checkRobots(URI uri) {
		URI robots = uri.resolve("/robots.txt");
		String content = "";
		try {
			HttpResponse<InputStream> response = get(robots, "text/plain");
			if (response.statusCode() == 200) {
				content = new String(readLimited(response), StandardCharsets.UTF_8);
			}
			else {
				close(response);
			}
		}
		catch (InvalidOfferException ex) {
			// robots.txt injoignable : la convention est de considérer la page autorisée.
		}
		String path = uri.getRawPath() == null || uri.getRawPath().isEmpty() ? "/" : uri.getRawPath();
		if (uri.getRawQuery() != null) {
			path += "?" + uri.getRawQuery();
		}
		if (!OfferPages.robotsAllows(content, path)) {
			throw new InvalidOfferException(
					"Ce site interdit la lecture automatique de cette page (robots.txt) : copie le texte de l'offre.");
		}
	}

	/** Refuse toute adresse locale ou privée, pour chaque adresse IP du nom (y compris après redirection). */
	static void checkPublicHost(String host) {
		InetAddress[] addresses;
		try {
			addresses = InetAddress.getAllByName(host);
		}
		catch (UnknownHostException ex) {
			throw new InvalidOfferException("Site introuvable : " + host);
		}
		for (InetAddress address : addresses) {
			byte[] raw = address.getAddress();
			boolean uniqueLocalV6 = raw.length == 16 && (raw[0] & 0xFE) == 0xFC;
			boolean carrierNat = raw.length == 4 && (raw[0] & 0xFF) == 100 && (raw[1] & 0xC0) == 64;
			if (address.isLoopbackAddress() || address.isSiteLocalAddress() || address.isLinkLocalAddress()
					|| address.isAnyLocalAddress() || address.isMulticastAddress() || uniqueLocalV6 || carrierNat) {
				throw new InvalidOfferException("Adresse refusée : seules les pages publiques d'Internet sont lues.");
			}
		}
	}

	private HttpResponse<InputStream> get(URI uri, String accept) {
		HttpRequest request = HttpRequest.newBuilder(uri)
			.timeout(Duration.ofSeconds(15))
			.header("User-Agent", USER_AGENT)
			.header("Accept", accept)
			.header("Accept-Language", "fr-FR,fr;q=0.9,en;q=0.5")
			.GET()
			.build();
		try {
			return this.http.send(request, HttpResponse.BodyHandlers.ofInputStream());
		}
		catch (IOException ex) {
			throw new InvalidOfferException("Page injoignable : " + uri.getHost());
		}
		catch (InterruptedException ex) {
			Thread.currentThread().interrupt();
			throw new InvalidOfferException("Téléchargement interrompu.");
		}
	}

	private static byte[] readLimited(HttpResponse<InputStream> response) {
		try (InputStream in = response.body()) {
			byte[] body = in.readNBytes(MAX_BYTES + 1);
			if (body.length > MAX_BYTES) {
				throw new InvalidOfferException("Page trop volumineuse.");
			}
			return body;
		}
		catch (IOException ex) {
			throw new InvalidOfferException("Lecture de la page interrompue.");
		}
	}

	private static void close(HttpResponse<InputStream> response) {
		try {
			response.body().close();
		}
		catch (IOException ex) {
			// Rien à faire : la réponse n'est pas utilisée.
		}
	}

	private static java.nio.charset.Charset charset(String contentType) {
		int index = contentType.indexOf("charset=");
		if (index >= 0) {
			try {
				return java.nio.charset.Charset.forName(contentType.substring(index + 8).replace("\"", "").strip());
			}
			catch (RuntimeException ex) {
				return StandardCharsets.UTF_8;
			}
		}
		return StandardCharsets.UTF_8;
	}
}
