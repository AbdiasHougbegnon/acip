-- I4 : collecte automatique des offres. Les sources sont des données (configurables), pas du code en dur.
ALTER TABLE job_offer DROP CONSTRAINT job_offer_source_check;
ALTER TABLE job_offer ADD CONSTRAINT job_offer_source_check CHECK (source IN ('TEXT', 'FILE', 'URL', 'CONNECTOR', 'EMAIL'));

CREATE TABLE discovery_source (
    id          uuid        PRIMARY KEY,
    kind        text        NOT NULL CHECK (kind IN ('LBA', 'EMAIL_ALERTS')),
    name        text        NOT NULL,
    enabled     boolean     NOT NULL DEFAULT true,
    config      jsonb       NOT NULL DEFAULT '{}',
    last_run_at timestamptz,
    last_status text,
    last_error  text,
    created_at  timestamptz NOT NULL DEFAULT now()
);

CREATE TABLE discovery_run (
    id          uuid        PRIMARY KEY,
    source_id   uuid        NOT NULL REFERENCES discovery_source (id) ON DELETE CASCADE,
    started_at  timestamptz NOT NULL DEFAULT now(),
    finished_at timestamptz,
    status      text        NOT NULL CHECK (status IN ('RUNNING', 'DONE', 'FAILED', 'SKIPPED')),
    found       int         NOT NULL DEFAULT 0,
    created     int         NOT NULL DEFAULT 0,
    message     text
);
CREATE INDEX discovery_run_source ON discovery_run (source_id, started_at DESC);

-- Dédoublonnage : une offre externe (source, identifiant) n'est importée qu'une fois.
CREATE TABLE discovered_offer (
    source_id   uuid        NOT NULL REFERENCES discovery_source (id) ON DELETE CASCADE,
    external_id text        NOT NULL,
    offer_id    uuid        REFERENCES job_offer (id) ON DELETE SET NULL,
    first_seen  timestamptz NOT NULL DEFAULT now(),
    last_seen   timestamptz NOT NULL DEFAULT now(),
    PRIMARY KEY (source_id, external_id)
);

-- Source par défaut : La bonne alternance, Île-de-France, métiers de l'informatique (modifiable dans l'appli).
INSERT INTO discovery_source (id, kind, name, config) VALUES (
    'a1c1b000-0000-4000-8000-000000000001', 'LBA', 'La bonne alternance (Île-de-France)',
    '{"romes": "M1801,M1810,M1805,M1806,M1802", "departements": ["75","77","78","91","92","93","94","95"], "targetDiplomaLevel": "7"}'
);
