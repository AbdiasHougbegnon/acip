-- Génération automatique des CV : quels contrats, chez quelles entreprises, pendant quelle période. Les règles datées
-- actives aujourd'hui remplacent la règle par défaut ; sans règle datée active, la règle par défaut s'applique.
CREATE TABLE auto_rule (
    id            uuid        PRIMARY KEY,
    name          text        NOT NULL,
    is_default    boolean     NOT NULL DEFAULT false,
    enabled       boolean     NOT NULL DEFAULT true,
    starts_on     date,
    ends_on       date,
    contracts     jsonb       NOT NULL,
    cac40         boolean     NOT NULL DEFAULT true,
    all_companies boolean     NOT NULL DEFAULT false,
    companies     jsonb       NOT NULL DEFAULT '[]',
    created_at    timestamptz NOT NULL DEFAULT now(),
    CHECK (ends_on >= starts_on),
    CHECK (NOT is_default OR (starts_on IS NULL AND ends_on IS NULL))
);
CREATE UNIQUE INDEX auto_rule_one_default ON auto_rule (is_default) WHERE is_default;

INSERT INTO auto_rule (id, name, is_default, contracts, cac40)
VALUES ('a1c1b000-0000-4000-8000-000000000101', 'Par défaut', true, '["STAGE", "ALTERNANCE", "CDI"]', true);
