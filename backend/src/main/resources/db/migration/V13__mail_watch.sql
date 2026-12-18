-- I4 : lecture des e-mails (alertes d'offres, réponses de recruteurs). La boîte n'est jamais modifiée :
-- les messages déjà traités sont retenus ici par leur Message-ID.
CREATE TABLE mail_seen (
    message_id   text        PRIMARY KEY,
    kind         text        NOT NULL,
    subject      text,
    processed_at timestamptz NOT NULL DEFAULT now()
);

INSERT INTO discovery_source (id, kind, name, config) VALUES (
    'a1c1b000-0000-4000-8000-000000000002', 'EMAIL_ALERTS', 'Alertes e-mail (boîte de réception)',
    '{"extraAlertDomains": [], "lookbackDays": 3}'
);
