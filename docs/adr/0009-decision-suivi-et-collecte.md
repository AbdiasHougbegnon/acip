# ADR 0009 — Approbation et suivi (I3), collecte des offres et pilote automatique (I4)

Date : 18/12/2026 · Statut : accepté · Étapes : I3, I4

## Décisions

1. **Une demande d'approbation par dossier prêt** (dernière version READY d'une offre, aucun contrôle bloquant).
   Délai de 35 minutes, rappel 10 minutes avant, puis expiration. **Le silence ne vaut jamais autorisation** :
   une demande expirée reste approuvable à la main, rien n'est envoyé.
2. **À l'approbation, les documents sont figés** dans la candidature (CV, lettre, rapport, texte de l'offre) :
   c'est cette version, et elle seule, qui est envoyée puis réutilisée pour l'entretien.
3. **Une offre n'est envoyée qu'une fois**, garanti par un index unique en base, pas seulement par le code.
4. **Historique complet** : chaque décision est un événement daté (`application_event`) ; rien n'est supprimé.
5. **Notifications** enregistrées d'abord en base (dédoublonnées), puis envoyées par e-mail si un SMTP est
   configuré. Les identifiants restent dans `.env` et ne passent jamais par un agent.
6. **Actualisation de l'interface par interrogation périodique** (10 à 30 s) plutôt que WebSocket : un seul
   utilisateur, sur sa machine ; l'équivalent demandé par le cahier des charges, sans composant de plus.
7. **Sources en base** (`discovery_source`), réglables dans l'appli. Première source : l'API publique
   La bonne alternance (`GET /job/v1/search`, clé gratuite, 60 appels par minute, usage gratuit pour le candidat),
   filtrée sur l'Île-de-France et les codes ROME de l'informatique. Collecte toutes les 2 heures ; un seul passage
   à la fois ; chaque passage est tracé. Sans clé, la source est « ignorée » : rien n'est simulé.
8. **Alertes e-mail** lues en IMAP, en lecture seule, toutes les 2 minutes (plus simple et plus robuste qu'IDLE
   pour une machine qui se met en veille). Les liens d'offres sont importés ; ceux de LinkedIn, Indeed et Glassdoor
   ne sont ouverts que si l'utilisateur l'a demandé (`ACIP_ALLOW_RESTRICTED_SITES`, refus par défaut car leurs
   conditions d'utilisation l'interdisent) ; sinon, ou si la page résiste, il est prévenu et colle le texte. Une convocation
   ou une réponse de recruteur déclenche une notification ; le statut n'est jamais changé sans l'utilisateur.
9. **Pilote automatique** : l'offre pertinente (priorité haute ou moyenne) la mieux classée sans dossier reçoit un
   dossier, un à la fois. Désactivable (`ACIP_AUTOPILOT=false`).

10. **Mode délégation**, désactivé par défaut (`ACIP_DELEGATION`) : approbation sans clic seulement si toutes les
    règles tiennent (adéquation minimale, tests ATS réussis, priorités, entreprises autorisées, limite par jour).
    Chaque approbation déléguée est un événement daté avec les règles appliquées, et une notification.
11. **RAG** : le profil d'un alternant tient dans le contexte du modèle ; la recherche de preuves se fait par règles
    sur le profil structuré, avec des embeddings calculés à la demande (ADR 0007). Un index pgvector persistant
    n'apporterait rien à cette taille ; il reste possible si le profil grossit (CV antérieurs, documents).

## Limites connues

- La clé La bonne alternance et les accès IMAP/SMTP sont à créer par l'utilisateur : non testés de bout en bout
  ici, seulement sur des réponses au format publié et des e-mails d'exemple.
- L'envoi lui-même reste manuel (« J'ai envoyé la candidature ») jusqu'à l'étape I7 (soumission dans Chrome).
