-- I2 : versions du CV généré pour une offre. Le contenu (JSON) est la source ; le PDF et le DOCX en sont rendus.
CREATE TABLE cv_version (
    id               uuid        PRIMARY KEY,
    offer_id         uuid        NOT NULL REFERENCES job_offer (id) ON DELETE CASCADE,
    version          int         NOT NULL CHECK (version >= 1),
    status           text        NOT NULL CHECK (status IN ('GENERATING', 'READY', 'BLOCKED', 'FAILED')),
    task_id          uuid        REFERENCES ai_task (id),
    profile_version  int         NOT NULL,
    cv               jsonb,
    plan             jsonb,
    error            text,
    created_at       timestamptz NOT NULL DEFAULT now(),
    updated_at       timestamptz NOT NULL DEFAULT now(),
    UNIQUE (offer_id, version)
);
