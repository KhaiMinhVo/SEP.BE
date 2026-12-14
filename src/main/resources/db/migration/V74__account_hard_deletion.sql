-- Account removal does not cascade through campaigns, payments or signed agreements.
-- Authentication/private operational rows are disposable; business rows retain a nullable owner.
DO $$
DECLARE
  fk record;
  delete_action text;
BEGIN
  FOR fk IN
    SELECT c.conname, c.conrelid::regclass AS relation, t.relname AS table_name,
           a.attname AS column_name
    FROM pg_constraint c
    JOIN pg_class t ON t.oid=c.conrelid
    JOIN pg_namespace n ON n.oid=t.relnamespace
    JOIN pg_attribute a ON a.attrelid=c.conrelid AND a.attnum=c.conkey[1]
    WHERE c.contype='f' AND c.confrelid='public."user"'::regclass
      AND n.nspname='public'
  LOOP
    IF fk.table_name = ANY(ARRAY[
      'refresh_token','external_identity','auth_exchange_code',
      'email_verification_otp','email_verification_delivery','password_setup_otp','password_reset_otp',
      'auth_session','google_login_session','meta_oauth_session','tiktok_oauth_session',
      'user_policy_acceptance','notification','cooperation_idempotency','campaign_duplicate_request'
    ]) THEN
      delete_action := 'CASCADE';
    ELSE
      delete_action := 'SET NULL';
      EXECUTE format('ALTER TABLE %s ALTER COLUMN %I DROP NOT NULL', fk.relation, fk.column_name);
    END IF;
    EXECUTE format('ALTER TABLE %s DROP CONSTRAINT %I', fk.relation, fk.conname);
    EXECUTE format('ALTER TABLE %s ADD CONSTRAINT %I FOREIGN KEY (%I) REFERENCES public."user"(id) ON DELETE %s',
                   fk.relation, fk.conname, fk.column_name, delete_action);
  END LOOP;

  -- A session removal must also remove session-bound tokens and OAuth challenges.
  FOR fk IN
    SELECT c.conname, c.conrelid::regclass AS relation, a.attname AS column_name
    FROM pg_constraint c
    JOIN pg_attribute a ON a.attrelid=c.conrelid AND a.attnum=c.conkey[1]
    WHERE c.contype='f' AND c.confrelid='public.auth_session'::regclass
  LOOP
    EXECUTE format('ALTER TABLE %s DROP CONSTRAINT %I', fk.relation, fk.conname);
    EXECUTE format('ALTER TABLE %s ADD CONSTRAINT %I FOREIGN KEY (%I) REFERENCES auth_session(id) ON DELETE CASCADE',
                   fk.relation, fk.conname, fk.column_name);
  END LOOP;
END $$;

-- Retain review provenance timestamps when the reviewer account is removed.
ALTER TABLE public_creator_metric DROP CONSTRAINT ck_metric_quality_review;
ALTER TABLE public_creator_metric ADD CONSTRAINT ck_metric_quality_review
  CHECK (quality_reviewed_by IS NULL OR quality_reviewed_at IS NOT NULL);

-- Keep immutable proposals/execution evidence immutable. The only exception is a
-- foreign-key action removing an account reference after that User has been deleted.
-- No payload, amount, timestamps, terms or other evidence fields may change.
CREATE OR REPLACE FUNCTION cooperation_proposal_immutable() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
  IF TG_OP='UPDATE' AND pg_trigger_depth()>1
     AND OLD.author_id IS NOT NULL AND NEW.author_id IS NULL
     AND NOT EXISTS (SELECT 1 FROM "user" WHERE id=OLD.author_id)
     AND (to_jsonb(NEW)-'author_id') = (to_jsonb(OLD)-'author_id') THEN
    RETURN NEW;
  END IF;
  RAISE EXCEPTION 'Cooperation proposals are immutable';
END $$;

CREATE OR REPLACE FUNCTION execution_immutable() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
  IF TG_OP='UPDATE' AND pg_trigger_depth()>1
     AND OLD.actor_id IS NOT NULL AND NEW.actor_id IS NULL
     AND NOT EXISTS (SELECT 1 FROM "user" WHERE id=OLD.actor_id)
     AND (to_jsonb(NEW)-'actor_id') = (to_jsonb(OLD)-'actor_id') THEN
    RETURN NEW;
  END IF;
  RAISE EXCEPTION 'Execution history is immutable';
END $$;
