-- I2 : offres importées (texte collé, fichier, page web) et leur analyse par la Crew « Job Intelligence ».
CREATE TABLE job_offer (
    id                uuid        PRIMARY KEY,
    source            text        NOT NULL CHECK (source IN ('TEXT', 'FILE', 'URL')),
    url               text,
    original_filename text,
    raw_text          text        NOT NULL,
    text_sha256       text        NOT NULL UNIQUE,
    title             text,
    company           text,
    location          text,
    status            text        NOT NULL CHECK (status IN ('ANALYZING', 'ANALYZED', 'FAILED')),
    analysis          jsonb,
    analysis_task_id  uuid        REFERENCES ai_task (id),
    analysis_error    text,
    created_at        timestamptz NOT NULL DEFAULT now(),
    updated_at        timestamptz NOT NULL DEFAULT now()
);

CREATE INDEX job_offer_created_idx ON job_offer (created_at DESC);

-- Rôle de modèle pour l'analyse d'offre (Crew 1) : même modèle que l'extraction par défaut.
INSERT INTO model_route (role, model, options) VALUES ('analyse_offre', 'qwen3.5', '{"think": false}')
ON CONFLICT (role) DO NOTHING;
