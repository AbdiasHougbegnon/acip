-- I7 : soumission dans Chrome après approbation. L'état suit la tâche ; « envoyée » seulement avec confirmation.
ALTER TABLE application ADD COLUMN submission_task_id uuid REFERENCES ai_task (id);
ALTER TABLE application ADD COLUMN submission_state text
    CHECK (submission_state IN ('QUEUED', 'NEEDS_USER', 'FAILED', 'DONE'));
ALTER TABLE application ADD COLUMN submission_report jsonb;
