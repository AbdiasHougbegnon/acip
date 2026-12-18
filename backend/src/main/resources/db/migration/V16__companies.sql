-- I8 : entreprises suivies (CAC 40 et ajouts) et leur site carrières. La liste est une donnée, modifiable dans
-- l'appli ; le type d'ATS et son identifiant sont à renseigner entreprise par entreprise (rien n'est deviné).
ALTER TABLE discovery_source DROP CONSTRAINT discovery_source_kind_check;
ALTER TABLE discovery_source ADD CONSTRAINT discovery_source_kind_check CHECK (kind IN ('LBA', 'EMAIL_ALERTS', 'CAREERS'));

INSERT INTO discovery_source (id, kind, name, config) VALUES (
    'a1c1b000-0000-4000-8000-000000000003', 'CAREERS', 'Sites carrières des entreprises suivies',
    '{"keywords": "alternance|alternant|apprenti|apprentissage|work-study|work study|apprenticeship", "locations": "paris|île-de-france|ile-de-france|hauts-de-seine|nanterre|la défense|la defense|courbevoie|puteaux|boulogne|issy|saint-denis|levallois|neuilly|rueil|massy|saclay|versailles|guyancourt|vélizy|velizy|montrouge|ivry|créteil|cergy|evry|noisy|marne-la-vallée|roissy|france"}'
);

CREATE TABLE company (
    id          uuid        PRIMARY KEY,
    name        text        NOT NULL UNIQUE,
    website     text,
    careers_url text,
    ats_kind    text        CHECK (ats_kind IN ('GREENHOUSE', 'LEVER', 'SMARTRECRUITERS')),
    ats_id      text,
    cac40       boolean     NOT NULL DEFAULT false,
    enabled     boolean     NOT NULL DEFAULT true,
    last_run_at timestamptz,
    last_status text,
    last_error  text,
    created_at  timestamptz NOT NULL DEFAULT now(),
    CHECK ((ats_kind IS NULL) = (ats_id IS NULL))
);

-- Composition du CAC 40 connue en 2025 : à vérifier et tenir à jour dans l'onglet Sources (Euronext publie la
-- composition officielle). Sites carrières et ATS à compléter.
INSERT INTO company (id, name, cac40) SELECT gen_random_uuid(), n, true FROM unnest(ARRAY[
    'Accor', 'Air Liquide', 'Airbus', 'ArcelorMittal', 'AXA', 'BNP Paribas', 'Bouygues', 'Bureau Veritas',
    'Capgemini', 'Carrefour', 'Crédit Agricole', 'Danone', 'Dassault Systèmes', 'Edenred', 'Engie',
    'EssilorLuxottica', 'Eurofins Scientific', 'Hermès', 'Kering', 'L''Oréal', 'Legrand', 'LVMH', 'Michelin',
    'Orange', 'Pernod Ricard', 'Publicis Groupe', 'Renault', 'Safran', 'Saint-Gobain', 'Sanofi',
    'Schneider Electric', 'Société Générale', 'Stellantis', 'STMicroelectronics', 'Teleperformance', 'Thales',
    'TotalEnergies', 'Unibail-Rodamco-Westfield', 'Veolia', 'Vinci']) AS n;
