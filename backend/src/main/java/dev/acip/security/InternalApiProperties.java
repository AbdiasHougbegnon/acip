package dev.acip.security;

import org.springframework.boot.context.properties.ConfigurationProperties;

/** Jeton partagé avec le worker IA. Vide = API interne fermée (refus par défaut). */
@ConfigurationProperties("acip.internal")
public record InternalApiProperties(String token) {

	public boolean enabled() {
		return this.token != null && !this.token.isBlank();
	}
}
