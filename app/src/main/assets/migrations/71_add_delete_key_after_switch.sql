-- v71：多 Key「用完即删」开关。
-- 开启后切到下一个 Key 时把上一个从列表里删掉，适合一次性额度 Key。
ALTER TABLE ai_providers ADD COLUMN deleteKeyAfterSwitch INTEGER NOT NULL DEFAULT 0;
