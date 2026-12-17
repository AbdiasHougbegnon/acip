package dev.acip.security;

import java.io.IOException;
import java.net.InetAddress;
import java.net.UnknownHostException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * Protège /internal/** : appel depuis la machine locale uniquement, avec le jeton du worker.
 * Comparaison en temps constant ; aucun détail sur le jeton n'est renvoyé.
 */
@Component
class InternalApiTokenFilter extends OncePerRequestFilter {

	static final String HEADER = "X-Acip-Worker-Token";

	private final InternalApiProperties properties;

	InternalApiTokenFilter(InternalApiProperties properties) {
		this.properties = properties;
	}

	@Override
	protected boolean shouldNotFilter(HttpServletRequest request) {
		return !request.getRequestURI().startsWith("/internal/");
	}

	@Override
	protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
			throws ServletException, IOException {
		if (!this.properties.enabled()) {
			reject(response, HttpServletResponse.SC_SERVICE_UNAVAILABLE, "API interne désactivée",
					"ACIP_WORKER_TOKEN n'est pas configuré.");
			return;
		}
		if (!isLoopback(request.getRemoteAddr())) {
			reject(response, HttpServletResponse.SC_FORBIDDEN, "Accès refusé", "Appel local uniquement.");
			return;
		}
		String presented = request.getHeader(HEADER);
		if (presented == null || !MessageDigest.isEqual(presented.getBytes(StandardCharsets.UTF_8),
				this.properties.token().getBytes(StandardCharsets.UTF_8))) {
			reject(response, HttpServletResponse.SC_UNAUTHORIZED, "Jeton invalide", "Jeton du worker absent ou faux.");
			return;
		}
		chain.doFilter(request, response);
	}

	private static boolean isLoopback(String address) {
		try {
			return address != null && InetAddress.getByName(address).isLoopbackAddress();
		}
		catch (UnknownHostException ex) {
			return false;
		}
	}

	private static void reject(HttpServletResponse response, int status, String title, String detail)
			throws IOException {
		response.setStatus(status);
		response.setContentType("application/problem+json");
		response.setCharacterEncoding(StandardCharsets.UTF_8.name());
		response.getWriter()
			.write("{\"title\":\"%s\",\"status\":%d,\"detail\":\"%s\"}".formatted(title, status, detail));
	}
}
