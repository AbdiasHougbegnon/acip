package dev.acip.offers.application;

/** Offre refusée (texte trop court, URL interdite, page illisible…). Le message est destiné à l'utilisateur. */
public class InvalidOfferException extends RuntimeException {

	public InvalidOfferException(String message) {
		super(message);
	}
}
