package dev.acip.security;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Set;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * Protection CSRF de l'API locale : toute requête qui modifie quelque chose sur /api/** doit porter l'en-tête
 * {@code X-Requested-By: acip}. Un site web tiers ouvert dans le navigateur ne peut pas ajouter cet en-tête sans
 * autorisation CORS, que le backend n'accorde jamais : il ne peut donc ni téléverser, ni modifier, ni supprimer.
 */
@Component
class ClientHeaderFilter extends OncePerRequestFilter {

	static final String HEADER = "X-Requested-By";

	static final String VALUE = "acip";

	private static final Set<String> SAFE_METHODS = Set.of("GET", "HEAD", "OPTIONS");

	@Override
	protected boolean shouldNotFilter(HttpServletRequest request) {
		return !request.getRequestURI().startsWith("/api/") || SAFE_METHODS.contains(request.getMethod());
	}

	@Override
	protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
			throws ServletException, IOException {
		if (!VALUE.equals(request.getHeader(HEADER))) {
			response.setStatus(HttpServletResponse.SC_FORBIDDEN);
			response.setContentType("application/problem+json");
			response.setCharacterEncoding(StandardCharsets.UTF_8.name());
			response.getWriter()
				.write("{\"title\":\"Requête refusée\",\"status\":403,\"detail\":\"En-tête X-Requested-By absent.\"}");
			return;
		}
		chain.doFilter(request, response);
	}
}
