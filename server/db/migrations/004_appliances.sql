-- Appliance records: who made it, what kind of thing it is, when and where it was bought, what
-- it cost, and whether the phone warns before its warranty ends (90 and 30 days before
-- warranty_end). A receipt is an attachment on the asset whose description is "Receipt".
ALTER TABLE assets
  ADD COLUMN brand            text,
  ADD COLUMN category         text,
  ADD COLUMN purchase_date    date,
  ADD COLUMN purchase_price   numeric(12,2) CHECK (purchase_price >= 0),
  ADD COLUMN bought_from      text,
  ADD COLUMN warranty_alerts  boolean NOT NULL DEFAULT true;

-- search now also covers brand, category and where it was bought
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
      setweight(to_tsvector('simple', coalesce(NEW.brand, '') || ' ' || coalesce(NEW.model, '') || ' ' || coalesce(NEW.serial, '')), 'A') ||
      setweight(to_tsvector('english', coalesce(NEW.category, '') || ' ' || coalesce(NEW.bought_from, '') || ' ' ||
                coalesce(NEW.location, '') || ' ' || coalesce(NEW.property, '') || ' ' ||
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
