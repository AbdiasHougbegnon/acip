-- I0 : file des tâches IA, journal des exécutions d'agents, configuration des modèles.
CREATE EXTENSION IF NOT EXISTS vector;

-- File des tâches IA. Le worker prend un bail (lease) ; un résultat n'est accepté
-- que s'il présente le jeton du bail en cours, non expiré.
CREATE TABLE ai_task (
    id               uuid        PRIMARY KEY,
    type             text        NOT NULL,
    status           text        NOT NULL CHECK (status IN ('PENDING', 'LEASED', 'DONE', 'DEAD')),
    priority         int         NOT NULL DEFAULT 0,
    idempotency_key  text        NOT NULL UNIQUE,
    payload          jsonb       NOT NULL DEFAULT '{}'::jsonb,
    result           jsonb,
    attempts         int         NOT NULL DEFAULT 0 CHECK (attempts >= 0),
    max_attempts     int         NOT NULL CHECK (max_attempts >= 1),
    lease_owner      text,
    lease_token      uuid,
    lease_expires_at timestamptz,
    available_at     timestamptz NOT NULL DEFAULT now(),
    last_error       text,
    created_at       timestamptz NOT NULL DEFAULT now(),
    updated_at       timestamptz NOT NULL DEFAULT now(),
    completed_at     timestamptz,
    CHECK ((status = 'LEASED') = (lease_token IS NOT NULL AND lease_expires_at IS NOT NULL))
);

CREATE INDEX ai_task_ready_idx ON ai_task (priority DESC, created_at) WHERE status = 'PENDING';
CREATE INDEX ai_task_lease_idx ON ai_task (lease_expires_at) WHERE status = 'LEASED';

-- Une ligne par tentative terminée (succès ou échec) : observabilité des agents (§34).
CREATE TABLE agent_run (
    id             uuid        PRIMARY KEY,
    task_id        uuid        NOT NULL REFERENCES ai_task (id),
    attempt        int         NOT NULL,
    worker_id      text        NOT NULL,
    status         text        NOT NULL CHECK (status IN ('SUCCEEDED', 'FAILED')),
    model          text,
    model_digest   text,
    prompt_version text,
    started_at     timestamptz,
    finished_at    timestamptz NOT NULL DEFAULT now(),
    duration_ms    bigint,
    prompt_tokens  int,
    output_tokens  int,
    error          text
);

CREATE INDEX agent_run_task_idx ON agent_run (task_id);

-- Rôle de tâche -> modèle Ollama. Les agents ne connaissent que des rôles.
CREATE TABLE model_route (
    role       text        PRIMARY KEY,
    model      text        NOT NULL,
    options    jsonb       NOT NULL DEFAULT '{}'::jsonb,
    updated_at timestamptz NOT NULL DEFAULT now()
);

-- Modèles installés, tels que le worker les observe dans Ollama.
CREATE TABLE model_inventory (
    name           text        PRIMARY KEY,
    digest         text        NOT NULL,
    size_bytes     bigint      NOT NULL,
    parameter_size text,
    quantization   text,
    family         text,
    capabilities   text[]      NOT NULL DEFAULT '{}',
    context_length int,
    loaded         boolean     NOT NULL DEFAULT false,
    reported_at    timestamptz NOT NULL DEFAULT now()
);

-- Mesures du banc d'essai, conservées pour comparer les modèles dans le temps.
CREATE TABLE model_benchmark (
    id                       uuid             PRIMARY KEY,
    model                    text             NOT NULL,
    model_digest             text,
    role                     text             NOT NULL,
    prompt_version           text             NOT NULL,
    output_tokens_per_second double precision,
    prompt_tokens_per_second double precision,
    ttft_ms                  bigint,
    load_ms                  bigint,
    total_ms                 bigint           NOT NULL,
    json_valid               boolean,
    passed                   boolean          NOT NULL,
    notes                    text,
    machine                  jsonb            NOT NULL DEFAULT '{}'::jsonb,
    measured_at              timestamptz      NOT NULL DEFAULT now()
);

CREATE INDEX model_benchmark_model_idx ON model_benchmark (model, role, measured_at DESC);
