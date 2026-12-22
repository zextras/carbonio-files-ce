-- SPDX-FileCopyrightText: 2026 Zextras <https://www.zextras.com>
--
-- SPDX-License-Identifier: AGPL-3.0-only

CREATE INDEX CONCURRENTLY IF NOT EXISTS node_trashed_node_id ON node (node_id)
  WHERE ancestor_ids = 'TRASH_ROOT' OR ancestor_ids LIKE 'TRASH!_ROOT,%' ESCAPE '!';
