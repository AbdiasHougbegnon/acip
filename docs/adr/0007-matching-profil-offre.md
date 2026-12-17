# ADR 0007 — Correspondance profil/offre : règles explicites, sens jamais pris pour une preuve

Date : 17/12/2026 · Statut : accepté · Étape : I2 (tranche 2)

## Contexte

Chaque offre analysée doit être comparée au profil : exigence par exigence, avec des scores justifiés et une
priorité. Le cahier des charges impose de ne pas confondre similarité sémantique et compétence réelle, et de ne
jamais fabriquer un score.

## Mesure

embeddinggemma sur des paires exigence / fait du profil (17/12/2026) : paires liées entre 0,50 et 0,62, paires sans
rapport entre 0,36 et 0,40. Mais une compétence voisine score plus haut qu'une vraie : « Scripting Bash » /
« Scripts PowerShell » = 0,63, « Maîtrise de Java » / « API REST en Java et Spring Boot » = 0,55.

## Décisions

1. **Niveaux par règles** (worker, tâche `match.compute`, sans LLM) : EXACT si tous les termes clés de l'exigence
   sont dans le profil, PARTIEL si une partie, INDIRECT si seule la proximité de sens dépasse 0,50, ABSENT sinon,
   INCONNU pour un savoir-être sans passage proche. Le diplôme se compare par niveau (Bac+N).
2. **La proximité de sens n'est jamais une preuve** : au mieux INDIRECT (« piste voisine »), valeur 0,25 dans le score.
3. **Scores publiés et recalculables** : couverture des exigences (poids = importance × 2 si obligatoire ; EXACT 1,
   PARTIEL 0,6, INDIRECT 0,25, ABSENT 0), présence des mots-clés pondérés, conditions (contrat, date, rythme, lieu).
   Adéquation = 60 % exigences + 30 % mots-clés + 10 % conditions.
4. **Seuls les faits verrouillés bloquent** (règle des faits du 17/12/2026) : niveau de diplôme insuffisant ou
   condition incompatible. Une compétence absente est listée « à ajouter au CV » : la rédaction pourra l'ajouter,
   marquée et à confirmer, et elle passera en tête des prérequis à réviser.
5. **Recalcul automatique** quand la version du profil ou l'analyse de l'offre change ; l'ancien score reste affiché,
   grisé, pendant le calcul. La copie du profil portée par la tâche est effacée une fois le résultat enregistré.

## Conséquences

- Les synonymes non écrits (« cybersécurité » / « sécurité informatique ») ne comptent pas comme EXACT : ils
  ressortent au mieux en INDIRECT. Une table de synonymes pourra être ajoutée si le besoin se confirme.
- Première mesure réelle (offre réelle anonymisée, administrateur systèmes) : 35 textes comparés en 3 s ; adéquation 50,
  priorité moyenne, aucun point bloquant, deux compétences à ajouter (bases réseau, Windows / Active Directory).
