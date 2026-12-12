-- Run once on a database created before 4.72.0 (the columns of the detailed statistics).
ALTER TABLE installs ADD COLUMN brand TEXT;
ALTER TABLE installs ADD COLUMN code TEXT;
ALTER TABLE installs ADD COLUMN mname TEXT;
ALTER TABLE installs ADD COLUMN dev TEXT;
ALTER TABLE installs ADD COLUMN rel TEXT;
ALTER TABLE installs ADD COLUMN patch TEXT;
ALTER TABLE installs ADD COLUMN cores INTEGER;
ALTER TABLE installs ADD COLUMN ram INTEGER;
ALTER TABLE installs ADD COLUMN disk INTEGER;
ALTER TABLE installs ADD COLUMN dfree INTEGER;
ALTER TABLE installs ADD COLUMN scr TEXT;
ALTER TABLE installs ADD COLUMN dpi INTEGER;
ALTER TABLE installs ADD COLUMN tv INTEGER;
ALTER TABLE installs ADD COLUMN theme TEXT;
ALTER TABLE installs ADD COLUMN inst TEXT;
CREATE TABLE IF NOT EXISTS device_names (model TEXT PRIMARY KEY, name TEXT NOT NULL);
-- Old rows only have "MAKER CODE" in model: derive the code and the brand from it.
UPDATE installs SET code = substr(model, instr(model, ' ') + 1), brand = substr(model, 1, instr(model, ' ') - 1) WHERE code IS NULL AND instr(model, ' ') > 0;
