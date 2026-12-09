-- Per-entry phone alerts. NULL = the default (a notification at the lead time and on the day, for
-- tasks, maintenance, agreements and events); [] = no alerts; otherwise a list of
-- {"kind": "notify"|"alarm", "days_before": 0.., "time": "HH:MM"|null}. The API checks the shape.
ALTER TABLE entries ADD COLUMN alerts jsonb
  CHECK (alerts IS NULL OR (jsonb_typeof(alerts) = 'array' AND jsonb_array_length(alerts) <= 10));
