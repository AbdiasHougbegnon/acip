-- I2 : tests ATS et boucle d'optimisation. Une version de CV passe par des cycles (0 = génération, puis 1 à 3
-- optimisations) ; chaque cycle garde son contenu et son rapport ATS. La version retient le meilleur cycle.
ALTER TABLE cv_version DROP CONSTRAINT cv_version_status_check;
ALTER TABLE cv_version ADD CONSTRAINT cv_version_status_check
    CHECK (status IN ('GENERATING', 'EVALUATING', 'OPTIMIZING', 'READY', 'BLOCKED', 'FAILED'));
ALTER TABLE cv_version ADD COLUMN cycle          int NOT NULL DEFAULT 0;
ALTER TABLE cv_version ADD COLUMN best_cycle     int;
ALTER TABLE cv_version ADD COLUMN report         jsonb;
ALTER TABLE cv_version ADD COLUMN ats_passed     int;
ALTER TABLE cv_version ADD COLUMN ats_applicable int;
ALTER TABLE cv_version ADD COLUMN ats_score      int;

CREATE TABLE cv_cycle (
    cv_version_id uuid        NOT NULL REFERENCES cv_version (id) ON DELETE CASCADE,
    cycle         int         NOT NULL CHECK (cycle >= 0),
    cv            jsonb       NOT NULL,
    report        jsonb,
    created_at    timestamptz NOT NULL DEFAULT now(),
    PRIMARY KEY (cv_version_id, cycle)
);
