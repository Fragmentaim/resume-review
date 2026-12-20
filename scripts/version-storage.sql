-- One-time upgrade. Stop the old writer before changing the file layout.
BEGIN;
ALTER TABLE resume_versions ADD COLUMN storage_key text, ADD COLUMN name text NOT NULL DEFAULT '';
UPDATE resume_versions SET storage_key = split_part(coalesce(nullif(original_key,''), pdf_key), '/', 1);
DO $$
BEGIN
  IF EXISTS (SELECT FROM workflow_runs WHERE status IN ('queued','running'))
     OR EXISTS (SELECT FROM resume_pages WHERE ocr_status IN ('queued','running')) THEN
    RAISE EXCEPTION 'Wait for outstanding work to finish before migration';
  END IF;
  IF EXISTS (SELECT FROM resume_versions WHERE storage_key = '')
     OR EXISTS (SELECT FROM resume_pages p JOIN resume_versions v ON v.id=p.version_id
                WHERE p.image_key <> v.storage_key || '/page-' || p.page_no || '.png')
     OR EXISTS (SELECT FROM resume_versions WHERE source='ai') THEN
    RAISE EXCEPTION 'Check page names and inline legacy AI styles before migration';
  END IF;
END $$;
ALTER TABLE resume_versions ALTER COLUMN storage_key SET NOT NULL,
  DROP COLUMN pdf_key, DROP COLUMN original_key, DROP COLUMN html_key,
  DROP COLUMN css_key, DROP COLUMN render_id, DROP COLUMN generated_by_run_id;
ALTER TABLE resume_pages DROP COLUMN image_key;
DROP INDEX IF EXISTS run_queue;
UPDATE workflow_runs SET status='failed' WHERE status='interrupted';
COMMIT;
