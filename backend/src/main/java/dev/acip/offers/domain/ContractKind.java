package dev.acip.offers.domain;

import java.util.regex.Pattern;

/**
 * Famille de contrat d'une offre, pour filtrer. L'intitulé décide d'abord (« Stage - … »), puis l'analyse, puis le
 * texte de l'annonce. Une annonce qui ne précise rien et n'est ni un stage ni une alternance est un emploi.
 */
public enum ContractKind {

	STAGE, ALTERNANCE, CDI, CDD, EMPLOI;

	private static final Pattern INTERNSHIP = Pattern.compile("(?iU)\\b(stages?|stagiaires?|intern|internship)\\b");

	private static final Pattern APPRENTICESHIP = Pattern
		.compile("(?iU)\\b(alternances?|alternante?s?|apprentissage|apprentie?s?|apprenticeship)\\b");

	/** Valeur schema.org seule sur sa ligne, telle que la page de l'offre la donne. */
	private static final Pattern PAGE_INTERN = Pattern.compile("(?m)^\\W*INTERN\\W*$");

	private static final Pattern PAGE_TEMPORARY = Pattern.compile("(?m)^\\W*TEMPORARY\\W*$");

	private static final Pattern PERMANENT = Pattern.compile("(?U)\\bCDI\\b|(?iU)\\bdur[ée]e ind[ée]termin[ée]e\\b");

	private static final Pattern FIXED_TERM = Pattern.compile("(?U)\\bCDD\\b|(?iU)\\bdur[ée]e d[ée]termin[ée]e\\b");

	private static final Pattern TYPE = Pattern.compile("\"contractType\"\\s*:\\s*\"([A-Z]+)\"");

	public static ContractKind of(JobOffer offer) {
		var type = offer.analysisJson() == null ? null : TYPE.matcher(offer.analysisJson());
		return of(type != null && type.find() ? type.group(1) : null, offer.title(), offer.rawText());
	}

	public static ContractKind of(String analysedType, String title, String rawText) {
		String text = rawText == null ? "" : rawText;
		String name = title != null ? title
				: text.lines().map(String::strip).filter(l -> !l.isEmpty()).findFirst().orElse("");
		boolean internship = INTERNSHIP.matcher(name).find();
		boolean apprenticeship = APPRENTICESHIP.matcher(name).find();
		if (internship != apprenticeship) {
			return internship ? STAGE : ALTERNANCE;
		}
		switch (analysedType == null ? "" : analysedType) {
			case "STAGE" -> {
				return STAGE;
			}
			case "ALTERNANCE" -> {
				return ALTERNANCE;
			}
			case "CDI" -> {
				return CDI;
			}
			case "CDD" -> {
				return CDD;
			}
			default -> {
				if (internship || PAGE_INTERN.matcher(text).find()) {
					return STAGE;
				}
				if (PERMANENT.matcher(text).find()) {
					return CDI;
				}
				return FIXED_TERM.matcher(text).find() || PAGE_TEMPORARY.matcher(text).find() ? CDD : EMPLOI;
			}
		}
	}

	public boolean isJob() {
		return this == CDI || this == CDD || this == EMPLOI;
	}

}
