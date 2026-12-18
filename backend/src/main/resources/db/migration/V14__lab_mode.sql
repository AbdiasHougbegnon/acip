-- I6 : mode laboratoire. Une version « lab » est construite sur un profil fictif : jamais proposée à l'envoi.
ALTER TABLE cv_version ADD COLUMN lab boolean NOT NULL DEFAULT false;
ALTER TABLE cv_version ADD COLUMN synthetic_profile jsonb;
