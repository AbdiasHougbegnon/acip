package dev.acip.aitasks.application;

import java.time.Duration;

import org.springframework.boot.context.properties.ConfigurationProperties;

/** Réglages de la file : durée du bail, nombre maximal de tentatives. */
@ConfigurationProperties("acip.ai-tasks")
public record AiTaskProperties(Duration leaseDuration, int maxAttempts, long reaperIntervalMs) {

	public AiTaskProperties {
		if (leaseDuration == null || leaseDuration.isNegative() || leaseDuration.isZero()) {
			leaseDuration = Duration.ofMinutes(10);
		}
		if (maxAttempts < 1) {
			maxAttempts = 5;
		}
		if (reaperIntervalMs < 1000) {
			reaperIntervalMs = 30_000;
		}
	}
}
