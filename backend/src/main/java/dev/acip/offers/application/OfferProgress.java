package dev.acip.offers.application;

import dev.acip.offers.domain.JobOffer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * Fait avancer les offres sans personne devant l'écran : résultat d'analyse enregistré dès que le worker l'a rendu,
 * puis comparaison avec le profil lancée et enregistrée. Sans ce passage, une offre collectée la nuit attendrait
 * l'ouverture de l'interface pour être analysée jusqu'au bout et recevoir un dossier.
 */
@Component
class OfferProgress {

	private static final Logger log = LoggerFactory.getLogger(OfferProgress.class);

	private final OfferService offers;

	private final OfferMatchService matches;

	OfferProgress(OfferService offers, OfferMatchService matches) {
		this.offers = offers;
		this.matches = matches;
	}

	@Scheduled(fixedDelayString = "${acip.offers.progress-interval-ms:15000}")
	void advance() {
		for (JobOffer offer : this.offers.list()) {
			if (offer.status() == JobOffer.Status.ANALYZED) {
				try {
					this.matches.forOffer(offer);
				}
				catch (RuntimeException ex) {
					log.warn("Offre {} : comparaison impossible pour l'instant ({})", offer.id(), ex.getMessage());
				}
			}
		}
	}
}
