-- Routage par défaut (dossier de conception, §7–8). Modifiable sans redéploiement :
-- PUT /api/v1/settings/models/{role}. Le rôle « embeddings » est fixé après le banc d'essai.
INSERT INTO model_route (role, model, options) VALUES
    ('classification',       'llama3.2', '{}'),
    ('extraction',           'qwen3.5',  '{"think": false}'),
    ('matching_explication', 'qwen3.5',  '{"think": false}'),
    ('strategie_expert',     'qwen3.5',  '{"think": false}'),
    ('redaction_cv',         'qwen3.5',  '{"think": false}'),
    ('redaction_lettre',     'qwen3.5',  '{"think": false}'),
    ('relecture',            'qwen3.5',  '{"think": false, "temperature": 0}');
