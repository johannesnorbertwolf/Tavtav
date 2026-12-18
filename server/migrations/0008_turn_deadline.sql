ALTER TABLE match_index ADD COLUMN turn_deadline INTEGER;
ALTER TABLE match_index ADD COLUMN end_reason TEXT;
CREATE INDEX match_index_without_turn_deadline ON match_index (match_id)
WHERE state = 'yourTurn' AND played = 1 AND turn_deadline IS NULL;
