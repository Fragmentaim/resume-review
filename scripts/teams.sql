BEGIN;
LOCK TABLE workflow_runs IN ACCESS EXCLUSIVE MODE;
DO $$
BEGIN
 IF EXISTS(SELECT 1 FROM workflow_runs WHERE status IN ('queued','processing')) THEN
  RAISE EXCEPTION 'finish active reviews before switching';
 END IF;
END $$;
CREATE TABLE IF NOT EXISTS annotations (
 id uuid PRIMARY KEY, version_id uuid NOT NULL REFERENCES resume_versions(id),
 agent_id text NOT NULL, block_ids jsonb NOT NULL, problem text NOT NULL,
 ignored boolean NOT NULL, created_at timestamptz
);
CREATE TABLE IF NOT EXISTS job_matches (
 id uuid PRIMARY KEY, version_id uuid NOT NULL REFERENCES resume_versions(id),
 job_title text NOT NULL, requirements jsonb NOT NULL, created_at timestamptz
);
INSERT INTO annotations(id,version_id,agent_id,block_ids,problem,ignored,created_at)
 SELECT f.id,r.version_id,CASE f.agent WHEN 'layout' THEN 'designer' ELSE 'editor' END,
 COALESCE((SELECT jsonb_agg(loc->>'blockId') FROM jsonb_array_elements(f.payload->'locations') loc WHERE loc ? 'blockId'),'[]'::jsonb),
 concat_ws(E'\n',f.payload->>'problem',NULLIF(f.payload->>'suggestion','')),false,f.created_at
 FROM review_findings f JOIN workflow_runs r ON f.run_id=r.id WHERE f.agent IN ('content','layout')
 ON CONFLICT(id) DO NOTHING;
INSERT INTO job_matches(id,version_id,job_title,requirements,created_at)
 SELECT r.id,r.version_id,'历史岗位匹配',jsonb_agg(jsonb_build_object(
 'requirement',f.payload->>'requirement','matched',(f.payload->>'status')='met','reason',f.payload->>'reason') ORDER BY f.created_at),r.created_at
 FROM review_findings f JOIN workflow_runs r ON f.run_id=r.id WHERE f.agent='job' GROUP BY r.id
 ON CONFLICT(id) DO NOTHING;
COMMIT;
