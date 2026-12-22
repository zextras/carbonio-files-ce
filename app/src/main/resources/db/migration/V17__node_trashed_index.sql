-- SPDX-FileCopyrightText: 2026 Zextras <https://www.zextras.com>
--
-- SPDX-License-Identifier: AGPL-3.0-only

CREATE INDEX IF NOT EXISTS node_trashed_node_id ON node (node_id)
  WHERE folder_id = 'TRASH_ROOT' OR ancestor_ids = 'TRASH_ROOT'
    OR ancestor_ids LIKE 'TRASH!_ROOT,%' ESCAPE '!';
