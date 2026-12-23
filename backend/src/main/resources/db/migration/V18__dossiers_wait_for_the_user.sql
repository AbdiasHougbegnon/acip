-- Un dossier prêt attend l'utilisateur sans limite de temps : les demandes déjà expirées sont rouvertes, pour la
-- dernière version de chaque offre qui n'a pas d'autre candidature en cours. Rien n'est approuvé ni envoyé.
UPDATE application a
SET status = 'PENDING_APPROVAL', approval_deadline = NULL, reminder_sent_at = NULL, updated_at = now()
FROM cv_version v
WHERE v.id = a.cv_version_id AND a.status = 'EXPIRED' AND v.status = 'READY' AND NOT v.lab
  AND v.version = (SELECT max(w.version) FROM cv_version w WHERE w.offer_id = a.offer_id AND NOT w.lab)
  AND NOT EXISTS (SELECT 1 FROM application b WHERE b.offer_id = a.offer_id AND b.id <> a.id
                  AND b.status NOT IN ('EXPIRED', 'CORRECTION_REQUESTED'));
