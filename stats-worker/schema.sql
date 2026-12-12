CREATE TABLE IF NOT EXISTS installs (
  id TEXT PRIMARY KEY, first_seen INTEGER, last_seen INTEGER,
  vc INTEGER, vn TEXT, sdk INTEGER, abi TEXT, model TEXT, lang TEXT, country TEXT,
  svc TEXT, stremio INTEGER, sess INTEGER,
  brand TEXT, code TEXT, mname TEXT, dev TEXT, rel TEXT, patch TEXT, cores INTEGER,
  ram INTEGER, disk INTEGER, dfree INTEGER, scr TEXT, dpi INTEGER, tv INTEGER, theme TEXT, inst TEXT
);
CREATE TABLE IF NOT EXISTS daily (day TEXT, id TEXT, PRIMARY KEY (day, id));
CREATE INDEX IF NOT EXISTS idx_last ON installs(last_seen);
-- model code (lower case, as Build.MODEL) -> the name the phone is sold under; filled by seed-names.py
CREATE TABLE IF NOT EXISTS device_names (model TEXT PRIMARY KEY, name TEXT NOT NULL);
-- messages shown once in the app (sent from the dashboard, read by the app at /announcements.json)
CREATE TABLE IF NOT EXISTS messages (
  id TEXT PRIMARY KEY, ar_title TEXT, ar_body TEXT, en_title TEXT, en_body TEXT,
  min INTEGER DEFAULT 0, max INTEGER DEFAULT 0, until TEXT DEFAULT '', url TEXT DEFAULT '',
  created INTEGER, active INTEGER DEFAULT 1
);
