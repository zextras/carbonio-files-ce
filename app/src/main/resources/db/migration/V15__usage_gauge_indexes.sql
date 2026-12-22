-- SPDX-FileCopyrightText: 2026 Zextras <https://www.zextras.com>
--
-- SPDX-License-Identifier: AGPL-3.0-only

CREATE INDEX CONCURRENTLY IF NOT EXISTS revision_timestamp ON revision (timestamp);
CREATE INDEX CONCURRENTLY IF NOT EXISTS node_active_file_owner_id ON node (owner_id)
  WHERE node_category = 2 AND hidden = false AND folder_id IS DISTINCT FROM 'TRASH_ROOT'
    AND (ancestor_ids IS NULL OR (ancestor_ids <> 'TRASH_ROOT' AND ancestor_ids NOT LIKE 'TRASH!_ROOT,%' ESCAPE '!'));
CREATE INDEX CONCURRENTLY IF NOT EXISTS node_trashed_node_id ON node (node_id)
  WHERE ancestor_ids = 'TRASH_ROOT' OR ancestor_ids LIKE 'TRASH!_ROOT,%' ESCAPE '!';
