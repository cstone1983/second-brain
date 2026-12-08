-- Home Brain schema v1.
-- Nothing is ever removed outright: rows get deleted_at. Every insert/update is recorded in
-- history by trigger, with changed_by taken from the transaction setting homebrain.actor
-- (the API sets it with SET LOCAL on every write).

CREATE EXTENSION IF NOT EXISTS pgcrypto;

CREATE OR REPLACE FUNCTION hb_actor() RETURNS text LANGUAGE sql STABLE AS $$
  SELECT COALESCE(NULLIF(current_setting('homebrain.actor', true), ''), 'system')
$$;

CREATE OR REPLACE FUNCTION hb_touch() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
  NEW.updated_at := now();
  RETURN NEW;
END $$;

-- entries ------------------------------------------------------------------------------------
CREATE TABLE entries (
  id               uuid PRIMARY KEY DEFAULT gen_random_uuid(),
  title            text NOT NULL DEFAULT '',
  body             text NOT NULL DEFAULT '',
  type             text NOT NULL DEFAULT 'capture'
                   CHECK (type IN ('capture','event','task','maintenance','agreement','note','reference')),
  area             text NOT NULL DEFAULT 'other',
  property         text,
  date             date,
  date_from        date,
  date_to          date,
  date_status      text NOT NULL DEFAULT 'unknown' CHECK (date_status IN ('exact','approximate','unknown')),
  next_due         date,
  lead_days        integer NOT NULL DEFAULT 0 CHECK (lead_days >= 0 AND lead_days <= 3650),
  recurrence       text CHECK (recurrence IS NULL OR recurrence ~ '^[1-9][0-9]{0,2} (day|week|month|year)s?$'),
  status           text NOT NULL DEFAULT 'open' CHECK (status IN ('open','done','cancelled')),
  done_at          timestamptz,
  source           text NOT NULL DEFAULT 'app' CHECK (source IN ('chat','app','telegram','n8n','folder','import')),
  review_status    text NOT NULL DEFAULT 'unreviewed' CHECK (review_status IN ('unreviewed','reviewed','needs_chris')),
  review_question  text,
  tags             text[] NOT NULL DEFAULT '{}',
  field_sources    jsonb NOT NULL DEFAULT '{}'::jsonb,
  search_vec       tsvector,
  created_at       timestamptz NOT NULL DEFAULT now(),
  updated_at       timestamptz NOT NULL DEFAULT now(),
  deleted_at       timestamptz,
  CHECK (date_from IS NULL OR date_to IS NULL OR date_from <= date_to)
);
CREATE INDEX entries_live_idx ON entries (review_status, type, area) WHERE deleted_at IS NULL;
CREATE INDEX entries_due_idx ON entries (next_due) WHERE deleted_at IS NULL AND status = 'open';
CREATE INDEX entries_date_idx ON entries (date) WHERE deleted_at IS NULL;
CREATE INDEX entries_search_idx ON entries USING gin (search_vec);
CREATE INDEX entries_tags_idx ON entries USING gin (tags);

-- people -------------------------------------------------------------------------------------
CREATE TABLE people (
  id               uuid PRIMARY KEY DEFAULT gen_random_uuid(),
  name             text NOT NULL,
  relationship     text,
  phone            text,
  email            text,
  notes            text NOT NULL DEFAULT '',
  tags             text[] NOT NULL DEFAULT '{}',
  review_status    text NOT NULL DEFAULT 'reviewed' CHECK (review_status IN ('unreviewed','reviewed','needs_chris')),
  review_question  text,
  field_sources    jsonb NOT NULL DEFAULT '{}'::jsonb,
  search_vec       tsvector,
  created_at       timestamptz NOT NULL DEFAULT now(),
  updated_at       timestamptz NOT NULL DEFAULT now(),
  deleted_at       timestamptz
);
CREATE INDEX people_search_idx ON people USING gin (search_vec);

-- assets -------------------------------------------------------------------------------------
CREATE TABLE assets (
  id                    uuid PRIMARY KEY DEFAULT gen_random_uuid(),
  name                  text NOT NULL,
  location              text,
  property              text,
  model                 text,
  serial                text,
  install_date          date,
  warranty_end          date,
  manual_attachment_id  uuid,
  notes                 text NOT NULL DEFAULT '',
  tags                  text[] NOT NULL DEFAULT '{}',
  review_status         text NOT NULL DEFAULT 'reviewed' CHECK (review_status IN ('unreviewed','reviewed','needs_chris')),
  review_question       text,
  field_sources         jsonb NOT NULL DEFAULT '{}'::jsonb,
  search_vec            tsvector,
  created_at            timestamptz NOT NULL DEFAULT now(),
  updated_at            timestamptz NOT NULL DEFAULT now(),
  deleted_at            timestamptz
);
CREATE INDEX assets_search_idx ON assets USING gin (search_vec);

-- attachments --------------------------------------------------------------------------------
CREATE TABLE attachments (
  id                 uuid PRIMARY KEY DEFAULT gen_random_uuid(),
  entry_id           uuid REFERENCES entries(id),
  asset_id           uuid REFERENCES assets(id),
  person_id          uuid REFERENCES people(id),
  file_path          text NOT NULL,
  original_name      text NOT NULL DEFAULT '',
  checksum           text NOT NULL,
  mime_type          text NOT NULL DEFAULT 'application/octet-stream',
  size_bytes         bigint NOT NULL DEFAULT 0,
  taken_at           timestamptz,
  thumbnail_path     text,
  extracted_text     text NOT NULL DEFAULT '',
  description        text NOT NULL DEFAULT '',
  extraction_status  text NOT NULL DEFAULT 'pending' CHECK (extraction_status IN ('pending','done','failed','skipped')),
  source             text NOT NULL DEFAULT 'app' CHECK (source IN ('chat','app','telegram','n8n','folder','import')),
  review_status      text NOT NULL DEFAULT 'unreviewed' CHECK (review_status IN ('unreviewed','reviewed','needs_chris')),
  review_question    text,
  field_sources      jsonb NOT NULL DEFAULT '{}'::jsonb,
  search_vec         tsvector,
  created_at         timestamptz NOT NULL DEFAULT now(),
  updated_at         timestamptz NOT NULL DEFAULT now(),
  deleted_at         timestamptz
);
CREATE UNIQUE INDEX attachments_checksum_live_idx ON attachments (checksum) WHERE deleted_at IS NULL;
CREATE INDEX attachments_entry_idx ON attachments (entry_id) WHERE deleted_at IS NULL;
CREATE INDEX attachments_asset_idx ON attachments (asset_id) WHERE deleted_at IS NULL;
CREATE INDEX attachments_search_idx ON attachments USING gin (search_vec);
CREATE INDEX attachments_extract_idx ON attachments (extraction_status) WHERE deleted_at IS NULL;

ALTER TABLE assets ADD CONSTRAINT assets_manual_fk FOREIGN KEY (manual_attachment_id) REFERENCES attachments(id);

-- links --------------------------------------------------------------------------------------
CREATE TABLE links (
  id          uuid PRIMARY KEY DEFAULT gen_random_uuid(),
  from_type   text NOT NULL CHECK (from_type IN ('entry','person','asset','attachment')),
  from_id     uuid NOT NULL,
  to_type     text NOT NULL CHECK (to_type IN ('entry','person','asset','attachment')),
  to_id       uuid NOT NULL,
  kind        text NOT NULL DEFAULT 'related',
  created_at  timestamptz NOT NULL DEFAULT now(),
  updated_at  timestamptz NOT NULL DEFAULT now(),
  deleted_at  timestamptz,
  CHECK (NOT (from_type = to_type AND from_id = to_id))
);
CREATE UNIQUE INDEX links_live_uniq ON links (from_type, from_id, to_type, to_id, kind) WHERE deleted_at IS NULL;
CREATE INDEX links_from_idx ON links (from_type, from_id) WHERE deleted_at IS NULL;
CREATE INDEX links_to_idx ON links (to_type, to_id) WHERE deleted_at IS NULL;

-- history ------------------------------------------------------------------------------------
CREATE TABLE history (
  id          bigserial PRIMARY KEY,
  table_name  text NOT NULL,
  row_id      uuid NOT NULL,
  action      text NOT NULL CHECK (action IN ('insert','update','soft_delete','restore')),
  old_value   jsonb,
  new_value   jsonb,
  changed_by  text NOT NULL,
  changed_at  timestamptz NOT NULL DEFAULT now(),
  txid        bigint NOT NULL DEFAULT txid_current()
);
CREATE INDEX history_row_idx ON history (table_name, row_id, id);
CREATE INDEX history_time_idx ON history (changed_at);

-- search vectors -----------------------------------------------------------------------------
CREATE OR REPLACE FUNCTION hb_search_vec() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
  IF TG_TABLE_NAME = 'entries' THEN
    NEW.search_vec :=
      setweight(to_tsvector('english', coalesce(NEW.title, '')), 'A') ||
      setweight(to_tsvector('english', array_to_string(coalesce(NEW.tags, '{}'::text[]), ' ')), 'B') ||
      setweight(to_tsvector('english', coalesce(NEW.body, '')), 'C');
  ELSIF TG_TABLE_NAME = 'people' THEN
    NEW.search_vec :=
      setweight(to_tsvector('english', coalesce(NEW.name, '')), 'A') ||
      setweight(to_tsvector('english', coalesce(NEW.relationship, '') || ' ' ||
                array_to_string(coalesce(NEW.tags, '{}'::text[]), ' ')), 'B') ||
      setweight(to_tsvector('english', coalesce(NEW.notes, '')), 'C');
  ELSIF TG_TABLE_NAME = 'assets' THEN
    NEW.search_vec :=
      setweight(to_tsvector('english', coalesce(NEW.name, '')), 'A') ||
      setweight(to_tsvector('simple', coalesce(NEW.model, '') || ' ' || coalesce(NEW.serial, '')), 'A') ||
      setweight(to_tsvector('english', coalesce(NEW.location, '') || ' ' || coalesce(NEW.property, '') || ' ' ||
                array_to_string(coalesce(NEW.tags, '{}'::text[]), ' ')), 'B') ||
      setweight(to_tsvector('english', coalesce(NEW.notes, '')), 'C');
  ELSIF TG_TABLE_NAME = 'attachments' THEN
    NEW.search_vec :=
      setweight(to_tsvector('english', coalesce(NEW.original_name, '') || ' ' || coalesce(NEW.description, '')), 'B') ||
      setweight(to_tsvector('english', coalesce(NEW.extracted_text, '')), 'C') ||
      setweight(to_tsvector('simple', coalesce(NEW.extracted_text, '')), 'D');
  END IF;
  RETURN NEW;
END $$;

-- history trigger ----------------------------------------------------------------------------
CREATE OR REPLACE FUNCTION hb_history() RETURNS trigger LANGUAGE plpgsql AS $$
DECLARE
  act text;
  o jsonb;
  n jsonb;
BEGIN
  IF TG_OP = 'DELETE' THEN
    RAISE EXCEPTION 'Home Brain never hard-deletes (%): set deleted_at instead', TG_TABLE_NAME;
  END IF;
  n := to_jsonb(NEW) - 'search_vec';
  IF TG_OP = 'INSERT' THEN
    act := 'insert';
    o := NULL;
  ELSE
    o := to_jsonb(OLD) - 'search_vec';
    IF (o - 'updated_at') = (n - 'updated_at') THEN
      RETURN NEW;  -- nothing actually changed
    END IF;
    IF OLD.deleted_at IS NULL AND NEW.deleted_at IS NOT NULL THEN
      act := 'soft_delete';
    ELSIF OLD.deleted_at IS NOT NULL AND NEW.deleted_at IS NULL THEN
      act := 'restore';
    ELSE
      act := 'update';
    END IF;
  END IF;
  INSERT INTO history (table_name, row_id, action, old_value, new_value, changed_by)
  VALUES (TG_TABLE_NAME, NEW.id, act, o, n, hb_actor());
  RETURN NEW;
END $$;

CREATE OR REPLACE FUNCTION hb_history_readonly() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
  RAISE EXCEPTION 'history is append-only';
END $$;

DO $$
DECLARE t text;
BEGIN
  FOREACH t IN ARRAY ARRAY['entries','people','assets','attachments','links'] LOOP
    EXECUTE format('CREATE TRIGGER %I_touch BEFORE UPDATE ON %I FOR EACH ROW EXECUTE FUNCTION hb_touch()', t, t);
    EXECUTE format('CREATE TRIGGER %I_history AFTER INSERT OR UPDATE ON %I FOR EACH ROW EXECUTE FUNCTION hb_history()', t, t);
    EXECUTE format('CREATE TRIGGER %I_nodelete BEFORE DELETE ON %I FOR EACH ROW EXECUTE FUNCTION hb_history()', t, t);
  END LOOP;
  FOREACH t IN ARRAY ARRAY['entries','people','assets','attachments'] LOOP
    EXECUTE format('CREATE TRIGGER %I_search BEFORE INSERT OR UPDATE ON %I FOR EACH ROW EXECUTE FUNCTION hb_search_vec()', t, t);
  END LOOP;
END $$;

CREATE TRIGGER history_append_only BEFORE UPDATE OR DELETE ON history
  FOR EACH ROW EXECUTE FUNCTION hb_history_readonly();
