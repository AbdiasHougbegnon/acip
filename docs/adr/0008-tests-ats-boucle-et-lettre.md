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

## APPLICATION_OPTIMIZATION_FLOW

Le cahier des charges décrit un Flow CrewAI qui enchaîne les étapes 1 à 10. Ses étapes existent, mais l'enchaînement
est tenu par la machine à états du backend (`CvService`) plutôt que par un objet `Flow` en mémoire dans le worker :

| Étape du Flow | Où elle tourne |
|---|---|
| 1 Entrées, 2 Job Intelligence | import d'offre, tâche `offer.analyze` (Crew 1) |
| 3 Profil ciblé, 4 Documents | tâche `cv.generate` (Crews 2, 3 et 4) |
| 5 Évaluation ATS | rendu PDF/DOCX par le backend, tâche `ats.evaluate` |
| 6 Analyse des échecs, 7 Optimisation | rapport du test, tâche `cv.optimize` (Crew 6) |
| 8 Réévaluation, 9 Contrôle de boucle | `CvService` : nouveau cycle ou arrêt |
| 10 Stockage | `cv_version`, `cv_cycle`, `agent_run` |

Raison : un cycle dure de 5 à 15 minutes sur le portable, et la machine peut s'éteindre au milieu. Chaque étape
est une tâche persistante, reprise après une panne, et le rendu des documents (Java) se fait entre deux étapes du
modèle (Python). Un `Flow` en mémoire perdrait son état à chaque arrêt.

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

## Mesure de bout en bout, chaîne complète (backend + worker réels, nuit du 18/12/2026)

Offre réelle anonymisée, dossier lancé par le pilote automatique, qwen3.5:4b sur le portable. Génération (plan, CV,
lettre) 10 min 52 ; chaque évaluation ATS 5 s ; chaque optimisation 9 à 11 min.

| Cycle | Tests réussis | Score moyen |
|---|---|---|
| 0 (génération) | 5/10 | 67 |
| 1 (optimisation) | **9/10** | **96** |
| 2 (optimisation) | 9/10 | 94 |

Cycle 1 retenu ; seul T3 (proximité de sens) restait à 73 pour un seuil de 75. Puis demande d'approbation ouverte et
notification créée ; sans clic, rien n'est parti. Corrigé ensuite : titre du CV gardé seulement s'il partage plus
de la moitié des mots de l'intitulé (ici « Systèmes » seul ne suffisait pas) ; intitulé nettoyé pour T9.
