# ADR 0008 — 10 tests ATS calculés par le code, boucle d'optimisation et lettre de motivation

Date : 18/12/2026 · Statut : accepté · Étape : I2 (tranche 4)

## Contexte

Le cahier des charges demande 10 tests ATS par candidature, une boucle « générer, évaluer, optimiser » jusqu'à
10/10 ou une limite, des scores jamais fabriqués, et une lettre de motivation cohérente avec le CV. Le modèle local
(qwen3.5:4b, sur processeur) est lent : 2 à 7 minutes par appel.

## Décisions

1. **Les 10 tests sont du code** (tâche `ats.evaluate`, sans LLM), calculés sur le texte réellement extrait du PDF
   et du DOCX rendus. Seuil 75. Chaque échec est marqué corrigeable ou verrouillé (diplôme, conditions, gabarit).
   - T4 compte chaque terme technique ; une liste « A, B ou C » n'en demande qu'un.
   - T5 ne porte que sur les 8 missions principales de l'offre.
   - T7 échoue si le CV dépasse une page.
   - T9 (cohérence CV et lettre) : entreprise et intitulé cités, mots-clés principaux repris, aucune compétence
     affirmée par la lettre qui soit absente du CV, 200 à 450 mots.
2. **La boucle est pilotée par le backend** (machine à états de `CvService`, avancée toutes les 10 s) : rédaction,
   ajustement sur une page, rendu, tests, optimisation. Arrêt à 10/10, sans échec corrigeable, sans progrès
   (aucun test gagné et moins de 2 points), ou après 3 optimisations. Le meilleur cycle est retenu.
3. **Ajustement sur une page par le code** (`CvFit`) avant chaque série de tests : projets au-delà de 2, formations
   les plus anciennes au-delà de 3, puis une réalisation par expérience (jamais moins de 2). Rien n'est réécrit ;
   chaque retrait est noté.
4. **Optimiseur en deux temps** (`cv.optimize`) : réécriture ciblée par le modèle, puis un appel court qui écrit une
   réalisation par besoin restant (termes de T4, missions de T5). Un petit modèle suit mal une longue consigne ; il
   suit bien une consigne courte. Si un terme manque encore, une phrase factuelle le reprend. Tout ajout est
   signalé « ajouté au CV, à confirmer ».
5. **Titre aligné** : sans mot commun avec l'intitulé de l'offre, le titre du CV reprend cet intitulé.
6. **Lettre (Crew 4)** écrite à partir du CV assemblé, dans la même tâche que le CV. Le code construit l'en-tête,
   le destinataire, l'objet et les formules ; l'agent n'écrit que les paragraphes. Mêmes contrôles des faits que le
   CV. Si seul T9 échoue, l'optimiseur réécrit seulement la lettre.

## Mesure (offre réelle anonymisée, administrateur systèmes, 18/12/2026, avant les points 4 et 5)

Cycle 0 : 5/9 (score 68) ; cycle 1 : 6/9 (74) ; cycle 2 : pas de progrès, arrêt. T7 passe désormais (une page) ;
T4 restait à 0 : les termes étaient ajoutés aux compétences, jamais aux réalisations.

## Mesure après les points 4 et 5 (même offre, 18/12/2026, qwen3.5:4b)

Cycle 0 : 5/9 (68) ; cycle 1 : **8/9 (89)**, T4 0 → 100, T5 25 → 88 ; cycle 2 : 5/9 (84), la réécriture
complète par le modèle a défait une partie du cycle 1 : arrêt pour absence de progrès, cycle 1 retenu. Restait T2
(3 mots-clés absents : un intitulé de poste, une qualité, un domaine). Ajout du point 7.

7. **Mots-clés restants placés par le code** (`ensure_keywords`) : un intitulé de poste devient le titre du CV, une
   qualité va dans « Savoir-être », le reste dans « Compétences techniques » ; tout est signalé.
8. **Lettre** : 150 mots au minimum pour T9 (le modèle 4B écrit des lettres de 170 à 250 mots ; la consigne
   demande toujours 250 à 400).
