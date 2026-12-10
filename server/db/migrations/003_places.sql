-- Saved places for "when I arrive / leave" reminders. The phone watches these itself (geofences);
-- only the places live here, never where the phone has been. Same rules as every table: soft
-- deletes only, every change kept in history.
CREATE TABLE places (
  id             uuid PRIMARY KEY DEFAULT gen_random_uuid(),
  name           text NOT NULL,
  address        text NOT NULL DEFAULT '',
  latitude       double precision NOT NULL CHECK (latitude BETWEEN -90 AND 90),
  longitude      double precision NOT NULL CHECK (longitude BETWEEN -180 AND 180),
  radius_m       integer NOT NULL DEFAULT 150 CHECK (radius_m BETWEEN 100 AND 2000),
  notes          text NOT NULL DEFAULT '',
  field_sources  jsonb NOT NULL DEFAULT '{}'::jsonb,
  created_at     timestamptz NOT NULL DEFAULT now(),
  updated_at     timestamptz NOT NULL DEFAULT now(),
  deleted_at     timestamptz
);
CREATE TRIGGER places_touch BEFORE UPDATE ON places FOR EACH ROW EXECUTE FUNCTION hb_touch();
CREATE TRIGGER places_history AFTER INSERT OR UPDATE ON places FOR EACH ROW EXECUTE FUNCTION hb_history();
CREATE TRIGGER places_nodelete BEFORE DELETE ON places FOR EACH ROW EXECUTE FUNCTION hb_history();
