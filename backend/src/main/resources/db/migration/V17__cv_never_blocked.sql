-- Rien ne bloque un CV : les phrases fausses sont retirées par le worker et signalées, le statut BLOCKED disparaît.
UPDATE cv_version SET status = 'READY', updated_at = now() WHERE status = 'BLOCKED';
ALTER TABLE cv_version DROP CONSTRAINT IF EXISTS cv_version_status_check;
ALTER TABLE cv_version ADD CONSTRAINT cv_version_status_check
    CHECK (status IN ('GENERATING', 'EVALUATING', 'OPTIMIZING', 'READY', 'FAILED'));
