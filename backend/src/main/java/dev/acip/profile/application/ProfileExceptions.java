package dev.acip.profile.application;

import java.util.UUID;

/** Erreurs métier du profil, traduites en réponses HTTP par ApiExceptionHandler. */
public final class ProfileExceptions {

	private ProfileExceptions() {
	}

	/** Le profil a été modifié ailleurs depuis sa lecture (verrou optimiste). */
	public static class VersionConflict extends RuntimeException {

		public VersionConflict() {
			super("Le profil a changé depuis ton dernier chargement : recharge-le avant d'enregistrer.");
		}
	}

	public static class DocumentNotFound extends RuntimeException {

		public DocumentNotFound(UUID id) {
			super("Document introuvable : " + id);
		}
	}
}
