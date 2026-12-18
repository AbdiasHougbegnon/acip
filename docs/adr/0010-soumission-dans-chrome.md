# ADR 0010 — Soumission d'une candidature approuvée dans Chrome

Date : 18/12/2026 · Statut : accepté · Étape : I7

## Contexte

Choix de l'utilisateur : « Valider » ouvre l'offre dans Chrome, remplit le formulaire et l'envoie quand rien ne
bloque. Le cahier des charges interdit de contourner les CAPTCHA et les restrictions des plateformes, d'envoyer
deux fois, et de prétendre qu'un envoi a eu lieu sans preuve.

## Décisions

1. **Playwright piloté par le worker** (tâche `application.submit`), sur le Chrome installé (canal « chrome ») et
   un **profil dédié** (`data/chrome-profile`) : les connexions aux sites de candidature y restent, les données de
   navigation personnelles de l'utilisateur n'y sont pas. Aucun modèle n'intervient.
2. **Règles explicites** : libellés de champ → valeurs du profil ; champs fichier → CV et lettre en PDF, rendus
   depuis les documents **figés à l'approbation** ; zone de message → texte de la lettre.
3. **Arrêts obligatoires, la main revient à l'utilisateur** : CAPTCHA ou vérification anti-robot, page de
   connexion, champ obligatoire inconnu, consentement obligatoire (sauf `ACIP_SUBMIT_ACCEPT_CONSENT=true`),
   bouton d'envoi introuvable. Notification « À finir dans Chrome » avec ce qui a déjà été rempli.
4. **« Envoyée » seulement avec une confirmation** lue dans la page après le clic (« merci pour votre
   candidature », « application received »…), capture d'écran gardée comme preuve. Sinon : à vérifier par
   l'utilisateur. L'index unique en base garantit toujours un seul envoi par offre.
5. **Réglages** : `ACIP_SUBMIT_AUTO` (lancer après « Valider »), `ACIP_SUBMIT_CLICK` (clic final, activé par
   choix de l'utilisateur), `ACIP_SUBMIT_ACCEPT_CONSENT` (désactivé par défaut).

6. **Envoi par e-mail** quand l'offre le demande (« envoyez votre candidature à … ») et qu'elle n'a pas d'adresse
   web utilisable : CV et lettre figés en pièces jointes, lettre dans le corps, depuis le SMTP de l'utilisateur.
   « Envoyée » quand le serveur accepte le message. Sans SMTP : à faire par l'utilisateur.

## Vérification

Tests du worker dans Chrome sans affichage sur des pages locales : formulaire rempli, envoyé, confirmation lue ;
sans autorisation de clic, formulaire rempli seulement ; CAPTCHA détecté, arrêt. Tests du backend : la
candidature reste « approuvée » tant que Chrome n'a pas vu de confirmation, puis passe « envoyée » avec la preuve.

## Limites

Les sites réels varient : les formulaires en plusieurs étapes, les listes déroulantes obligatoires et les ATS qui
exigent un compte s'arrêtent sur « à finir par toi ». Des adaptateurs par ATS (étape I8) élargiront la couverture.
