CREATE TABLE IF NOT EXISTS installs (
  id TEXT PRIMARY KEY, first_seen INTEGER, last_seen INTEGER,
  vc INTEGER, vn TEXT, sdk INTEGER, abi TEXT, model TEXT, lang TEXT, country TEXT,
  svc TEXT, stremio INTEGER
);
CREATE TABLE IF NOT EXISTS daily (day TEXT, id TEXT, PRIMARY KEY (day, id));
CREATE INDEX IF NOT EXISTS idx_last ON installs(last_seen);
