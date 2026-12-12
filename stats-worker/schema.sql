CREATE TABLE IF NOT EXISTS installs (
  id TEXT PRIMARY KEY, first_seen INTEGER, last_seen INTEGER,
  vc INTEGER, vn TEXT, sdk INTEGER, abi TEXT, model TEXT, lang TEXT, country TEXT,
  svc TEXT, stremio INTEGER,
  brand TEXT, code TEXT, mname TEXT, dev TEXT, rel TEXT, patch TEXT, cores INTEGER,
  ram INTEGER, disk INTEGER, dfree INTEGER, scr TEXT, dpi INTEGER, tv INTEGER, theme TEXT, inst TEXT
);
CREATE TABLE IF NOT EXISTS daily (day TEXT, id TEXT, PRIMARY KEY (day, id));
CREATE INDEX IF NOT EXISTS idx_last ON installs(last_seen);
-- model code (lower case, as Build.MODEL) -> the name the phone is sold under; filled by seed-names.py
CREATE TABLE IF NOT EXISTS device_names (model TEXT PRIMARY KEY, name TEXT NOT NULL);
