-- Only used if the new application fails its first startup health check.
BEGIN;
ALTER TABLE resume_versions ADD COLUMN original_key text, ADD COLUMN pdf_key text,
  ADD COLUMN html_key text, ADD COLUMN css_key text, ADD COLUMN render_id text,
  ADD COLUMN generated_by_run_id uuid;
UPDATE resume_versions v SET
  original_key = CASE WHEN source='upload' THEN storage_key || '/resume.' || lower(regexp_replace(original_name, '^.*\.', '')) ELSE '' END,
  pdf_key = CASE WHEN original_name ~* '\.(png|jpe?g)$' THEN '' ELSE storage_key || '/resume.pdf' END,
  html_key = CASE WHEN source='ai' THEN storage_key || '/resume.html' ELSE '' END,
  render_id = CASE WHEN source='ai' THEN storage_key ELSE '' END,
  generated_by_run_id = (SELECT id FROM workflow_runs WHERE result_version_id=v.id);
ALTER TABLE resume_pages ADD COLUMN image_key text;
UPDATE resume_pages p SET image_key = v.storage_key || '/page-' || p.page_no || '.png'
  FROM resume_versions v WHERE p.version_id=v.id;
ALTER TABLE resume_pages ALTER COLUMN image_key SET NOT NULL;
ALTER TABLE resume_versions ALTER COLUMN pdf_key SET NOT NULL, DROP COLUMN storage_key, DROP COLUMN name;
COMMIT;
