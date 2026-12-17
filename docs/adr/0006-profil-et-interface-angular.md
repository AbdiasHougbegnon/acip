# ADR 0006 — Profil en JSON validé, documents versionnés, interface Angular

Date : 17/12/2026 · Statut : accepté · Étape : I1

## Contexte

L'étape I1 crée le profil du candidat, source de tous les CV et lettres. L'utilisateur téléverse dans l'appli un
document brut (pas forcément un CV) et une photo, peut en ajouter de nouvelles versions et supprimer les anciennes.
Les faits verrouillés (identité, formations, diplômes et niveaux, certifications, entreprises et dates) ne doivent
jamais être réécrits par un agent ; compétences et missions sont libres.

## Décisions

1. **Profil stocké en un document JSON** (`profile.data`, `jsonb`) validé par le backend (Bean Validation sur des
   records Java) et décrit par [`contracts/profile.v1.schema.json`](../../contracts/profile.v1.schema.json).
   Un seul utilisateur, un profil lu et écrit en entier : une trentaine de tables n'apporterait rien ici.
   Verrou optimiste par numéro de version : un enregistrement fondé sur une version périmée est refusé (409).
2. **Chaque élément porte un identifiant et une origine** (`DOCUMENT` + id du document, `USER`, `AGENT`) : c'est la
   base de la traçabilité exigée pour les CV (chaque phrase reliée à sa source).
3. **Documents versionnés sur disque, hors dépôt** (`data/files`, nom généré, empreinte SHA-256 en base), une version
   active par type. Le type est reconnu par le contenu (signature du fichier), jamais par le nom. Supprimer une
   version efface le fichier, le texte extrait, le brouillon, les questions et la charge utile de la tâche IA.
4. **Texte lu côté Java** (PDFBox, Apache POI), **extraction par le worker** (tâche `profile.extract`, rôle
   `extraction`). Le brouillon n'entre jamais seul dans le profil : l'utilisateur le relit et le reprend section par
   section, sans écraser ce qu'il a saisi.
5. **Pas de CrewAI pour I1** : l'extraction est un seul appel structuré. CrewAI arrive avec le Flow de candidature
   (I2), où plusieurs agents collaborent.
6. **Interface Angular 22** (composants autonomes, signaux, Vitest), choix de l'utilisateur. En développement, le
   serveur Angular relaie `/api` vers le backend : même origine, aucune autorisation CORS.
7. **Protection CSRF par en-tête** : toute requête d'écriture sur `/api/**` doit porter `X-Requested-By: acip`. Un
   site tiers ne peut pas l'ajouter sans autorisation CORS, que le backend n'accorde jamais.

## Conséquences

- Les recherches dans le profil (matching, RAG) liront le JSON ; si un besoin de requête fine apparaît, des index
  `jsonb` ou une table dérivée suffiront.
- Angular 22 exige Node 22.22 ou plus récent.
- Mesure sur ce portable : llama3.2 extrait en 1 min 49 un document d'une page, mais oublie l'identité, les formations
  et les expériences. L'extraction doit donc rester sur qwen3.5 (route par défaut).
- Mesure du 17/12/2026 avec qwen3.5 sur le profil fictif : avec un schéma JSON aux clés facultatives, le modèle rend
  un profil presque vide (1 certification, 2 expériences, aucune identité ni compétence, 511 tokens, 3 min 12) ;
  avec toutes les clés exigées, il rend un profil complet (identité, 2 formations, 1 certification, 2 expériences,
  2 projets, 14 compétences, 2 langues, préférences ; 1 741 tokens, 8 min 42). Le worker exige donc toutes les clés
  de tout schéma envoyé à Ollama (`require_all_keys`, prompt `profile-extract.v2`).
