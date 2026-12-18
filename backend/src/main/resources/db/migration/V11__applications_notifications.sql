-- I3 : candidatures (approbation, délai, envoi, suivi), historique des événements et notifications.

CREATE TABLE application (
    id                   uuid        PRIMARY KEY,
    offer_id             uuid        NOT NULL REFERENCES job_offer (id) ON DELETE CASCADE,
    cv_version_id        uuid        NOT NULL REFERENCES cv_version (id) ON DELETE CASCADE,
    status               text        NOT NULL CHECK (status IN ('PENDING_APPROVAL', 'ON_HOLD', 'APPROVED',
                                         'REJECTED', 'CORRECTION_REQUESTED', 'EXPIRED', 'SUBMITTED', 'REPLIED',
                                         'INTERVIEW', 'CLOSED')),
    approval_deadline    timestamptz,
    reminder_sent_at     timestamptz,
    decided_at           timestamptz,
    decision_note        text,
    -- Documents figés au moment de l'approbation : la version envoyée ne change plus.
    sent_documents       jsonb,
    submitted_at         timestamptz,
    submission_channel   text,
    submission_proof     text,
    outcome              text,
    created_at           timestamptz NOT NULL DEFAULT now(),
    updated_at           timestamptz NOT NULL DEFAULT now(),
    UNIQUE (cv_version_id)
);
-- Une seule candidature envoyée par offre : aucune candidature ne part deux fois.
CREATE UNIQUE INDEX application_one_submission_per_offer ON application (offer_id)
    WHERE status IN ('SUBMITTED', 'REPLIED', 'INTERVIEW', 'CLOSED') AND submitted_at IS NOT NULL;
CREATE INDEX application_status ON application (status);

CREATE TABLE application_event (
    id             uuid        PRIMARY KEY,
    application_id uuid        NOT NULL REFERENCES application (id) ON DELETE CASCADE,
    type           text        NOT NULL,
    data           jsonb       NOT NULL DEFAULT '{}',
    created_at     timestamptz NOT NULL DEFAULT now()
);
CREATE INDEX application_event_app ON application_event (application_id, created_at);

CREATE TABLE notification (
    id          uuid        PRIMARY KEY,
    type        text        NOT NULL,
    title       text        NOT NULL,
    body        text        NOT NULL DEFAULT '',
    link        text,
    dedup_key   text        UNIQUE,
    emailed_at  timestamptz,
    read_at     timestamptz,
    created_at  timestamptz NOT NULL DEFAULT now()
);
CREATE INDEX notification_unread ON notification (created_at DESC) WHERE read_at IS NULL;
