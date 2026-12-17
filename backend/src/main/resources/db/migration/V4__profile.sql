-- I1 : profil du candidat, documents téléversés (versionnés), questions « À compléter ».

-- Un seul utilisateur : une seule ligne de profil (id = 1). Le contenu est un document JSON
-- validé par le backend (contracts/profile.v1.schema.json) ; « version » sert au verrou optimiste.
CREATE TABLE profile (
    id         int         PRIMARY KEY CHECK (id = 1),
    data       jsonb       NOT NULL,
    version    int         NOT NULL DEFAULT 0,
    updated_at timestamptz NOT NULL DEFAULT now()
);

-- Documents téléversés : document source (parcours) ou photo. Plusieurs versions par type,
-- une seule active. Le fichier est sur disque (hors dépôt), la base garde son empreinte.
CREATE TABLE profile_document (
    id                 uuid        PRIMARY KEY,
    kind               text        NOT NULL CHECK (kind IN ('SOURCE', 'PHOTO')),
    version            int         NOT NULL CHECK (version >= 1),
    original_filename  text        NOT NULL,
    media_type         text        NOT NULL,
    size_bytes         bigint      NOT NULL CHECK (size_bytes > 0),
    sha256             text        NOT NULL,
    storage_name       text        NOT NULL UNIQUE,
    active             boolean     NOT NULL DEFAULT false,
    uploaded_at        timestamptz NOT NULL DEFAULT now(),
    -- Extraction (documents SOURCE uniquement).
    extracted_text     text,
    extraction_status  text        CHECK (extraction_status IN ('PENDING', 'DONE', 'FAILED')),
    extraction_task_id uuid        REFERENCES ai_task (id),
    extraction_result  jsonb,
    extraction_error   text,
    UNIQUE (kind, version),
    CHECK ((kind = 'PHOTO') = (extraction_status IS NULL))
);

CREATE UNIQUE INDEX profile_document_one_active_idx ON profile_document (kind) WHERE active;

-- Questions proposées par l'extraction quand une information manque ou reste vague.
-- Les contrôles déterministes (dates absentes, etc.) sont calculés à la volée, pas stockés.
CREATE TABLE profile_question (
    id          uuid        PRIMARY KEY,
    document_id uuid        REFERENCES profile_document (id) ON DELETE CASCADE,
    question    text        NOT NULL,
    status      text        NOT NULL DEFAULT 'OPEN' CHECK (status IN ('OPEN', 'DONE', 'DISMISSED')),
    created_at  timestamptz NOT NULL DEFAULT now(),
    updated_at  timestamptz NOT NULL DEFAULT now()
);
