package dev.acip.profile.application;

/** Fichier refusé (format, taille, contenu illisible). Le message est destiné à l'utilisateur. */
public class InvalidUploadException extends RuntimeException {

	public InvalidUploadException(String message) {
		super(message);
	}
}
