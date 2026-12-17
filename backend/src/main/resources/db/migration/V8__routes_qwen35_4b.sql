-- Mesures du 17/12/2026 sur le portable (CPU, 16 Go) : qwen3.5:4b analyse une offre en 4 à 5 min contre 8 à 9 min
-- pour qwen3.5 (9B), à qualité équivalente, et rédige un CV en 7 min 39 contre 11 min 41 ; l'utilisateur a préféré
-- son CV (détaillé et précis). Le 9B reste sur l'extraction du profil (rare, non mesurée sur le 4B).
-- Seules les routes encore à leur valeur d'origine changent : un réglage fait par l'utilisateur est conservé.
UPDATE model_route SET model = 'qwen3.5:4b', updated_at = now()
WHERE role IN ('analyse_offre', 'strategie_expert', 'redaction_cv') AND model = 'qwen3.5';
