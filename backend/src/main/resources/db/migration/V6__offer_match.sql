-- I2 : correspondance entre le profil et une offre (matrice, scores, priorité), calculée par le worker.
-- Une ligne par offre ; recalculée quand la version du profil ou l'analyse de l'offre change.
CREATE TABLE offer_match (
    offer_id          uuid        PRIMARY KEY REFERENCES job_offer (id) ON DELETE CASCADE,
    profile_version   int         NOT NULL,
    analysis_task_id  uuid        NOT NULL,
    status            text        NOT NULL CHECK (status IN ('COMPUTING', 'DONE', 'FAILED')),
    task_id           uuid        REFERENCES ai_task (id),
    result            jsonb,
    fit               int         CHECK (fit BETWEEN 0 AND 100),
    priority          text        CHECK (priority IN ('HAUTE', 'MOYENNE', 'BASSE')),
    error             text,
    updated_at        timestamptz NOT NULL DEFAULT now()
);
