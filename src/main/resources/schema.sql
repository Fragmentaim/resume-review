CREATE TABLE IF NOT EXISTS users (
    id uuid PRIMARY KEY,
    email text NOT NULL UNIQUE,
    role text NOT NULL,
    enabled boolean NOT NULL,
    created_at timestamptz NOT NULL
);

CREATE TABLE IF NOT EXISTS email_login_codes (
    email text PRIMARY KEY,
    digest text NOT NULL,
    sent_at timestamptz NOT NULL,
    expires_at timestamptz NOT NULL,
    attempts bigint NOT NULL
);

CREATE TABLE IF NOT EXISTS resume_documents (
    id uuid PRIMARY KEY,
    owner_id uuid NOT NULL REFERENCES users(id),
    title text NOT NULL,
    current_version_id uuid,
    last_version_no integer NOT NULL DEFAULT 1,
    created_at timestamptz,
    updated_at timestamptz
);
CREATE INDEX IF NOT EXISTS idx_resume_documents_owner_id ON resume_documents(owner_id);
CREATE INDEX IF NOT EXISTS idx_resume_documents_updated_at ON resume_documents(updated_at);

CREATE TABLE IF NOT EXISTS resume_versions (
    id uuid PRIMARY KEY,
    document_id uuid NOT NULL REFERENCES resume_documents(id) DEFERRABLE INITIALLY DEFERRED,
    version_no bigint NOT NULL,
    parent_version_id uuid REFERENCES resume_versions(id),
    source text NOT NULL,
    original_name text,
    name text NOT NULL DEFAULT '',
    storage_key text NOT NULL UNIQUE,
    created_at timestamptz,
    CONSTRAINT doc_version UNIQUE (document_id,version_no)
);

DO '
DECLARE fk name;
BEGIN
    IF NOT EXISTS (SELECT FROM pg_attribute WHERE attrelid=''resume_documents''::regclass
                   AND attname=''last_version_no'' AND NOT attisdropped) THEN
        ALTER TABLE resume_documents ADD COLUMN last_version_no integer NOT NULL DEFAULT 1;
        UPDATE resume_documents d SET last_version_no=v.n
        FROM (SELECT document_id,max(version_no) AS n FROM resume_versions GROUP BY document_id) v
        WHERE d.id=v.document_id;
    END IF;
    SELECT conname INTO fk FROM pg_constraint
    WHERE conrelid=''resume_versions''::regclass AND confrelid=''resume_documents''::regclass
      AND contype=''f'' AND NOT condeferred;
    IF FOUND THEN
        EXECUTE format(''ALTER TABLE resume_versions ALTER CONSTRAINT %I DEFERRABLE INITIALLY DEFERRED'', fk);
    END IF;
    IF NOT EXISTS (SELECT FROM pg_constraint WHERE conrelid=''resume_documents''::regclass
                   AND conname=''current_version_fk'') THEN
        ALTER TABLE resume_documents ADD CONSTRAINT current_version_fk FOREIGN KEY(current_version_id)
            REFERENCES resume_versions(id) DEFERRABLE INITIALLY DEFERRED;
    END IF;
END;';

CREATE TABLE IF NOT EXISTS resume_pages (
    version_id uuid NOT NULL REFERENCES resume_versions(id) ON DELETE CASCADE,
    page_no bigint NOT NULL,
    width bigint,
    height bigint,
    ocr_status text NOT NULL DEFAULT 'queued',
    ocr_job_id text,
    ocr_blocks jsonb,
    PRIMARY KEY (version_id,page_no)
);
CREATE INDEX IF NOT EXISTS idx_resume_pages_ocr_status ON resume_pages(ocr_status);

CREATE TABLE IF NOT EXISTS annotations (
 id uuid PRIMARY KEY, version_id uuid NOT NULL REFERENCES resume_versions(id) ON DELETE CASCADE,
 agent_id text NOT NULL, block_ids jsonb NOT NULL, problem text NOT NULL,
 ignored boolean NOT NULL, created_at timestamptz
);
CREATE TABLE IF NOT EXISTS job_matches (
 id uuid PRIMARY KEY, version_id uuid NOT NULL REFERENCES resume_versions(id) ON DELETE CASCADE,
 job_title text NOT NULL, requirements jsonb NOT NULL, created_at timestamptz
);
CREATE INDEX IF NOT EXISTS idx_annotations_version_id ON annotations(version_id);
CREATE INDEX IF NOT EXISTS idx_job_matches_version_id ON job_matches(version_id);

-- Upgrade existing version_id constraints once. Fresh tables already cascade.
DO '
DECLARE fk record;
BEGIN
    FOR fk IN
        SELECT c.conrelid::regclass AS child, c.conname
        FROM pg_constraint c JOIN pg_attribute a ON a.attrelid=c.conrelid AND c.conkey=ARRAY[a.attnum]
        WHERE c.confrelid=''resume_versions''::regclass AND c.contype=''f'' AND c.confdeltype<>''c''
          AND a.attname=''version_id'' AND c.conrelid IN
              (''resume_pages''::regclass, ''annotations''::regclass, ''job_matches''::regclass)
    LOOP
        EXECUTE format(''ALTER TABLE %s DROP CONSTRAINT %I, ADD CONSTRAINT %I
            FOREIGN KEY(version_id) REFERENCES resume_versions(id) ON DELETE CASCADE'',
            fk.child, fk.conname, fk.conname);
    END LOOP;
END;';

CREATE OR REPLACE FUNCTION revoke_user_sessions() RETURNS trigger LANGUAGE plpgsql AS '
BEGIN
    DELETE FROM spring_session WHERE principal_name = NEW.id::text;
    RETURN NEW;
END;';

CREATE OR REPLACE TRIGGER revoke_user_sessions
AFTER UPDATE OF enabled, role ON users
FOR EACH ROW WHEN ((OLD.enabled AND NOT NEW.enabled) OR OLD.role IS DISTINCT FROM NEW.role)
EXECUTE FUNCTION revoke_user_sessions();
