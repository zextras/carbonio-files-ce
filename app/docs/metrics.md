# Metrics

Scraped from `GET /internal/metrics`. The usage gauges are database-wide and refreshed every
`carbonio.metrics.usage.refresh-interval`; a gauge appears after its first successful refresh and
keeps its last value if a later refresh fails. The counters are in-memory, start at 0 on every boot
and every series exists from startup.

## Usage gauges

| Metric | Labels | Meaning |
| ------ | ------ | ------- |
| `carbonio_usage_files_nodes` | `type` | Nodes by type, roots excluded |
| `carbonio_usage_files_bytes` | | Bytes of all stored versions, trash and closed accounts included |
| `carbonio_usage_files_owners` | | Distinct owners of at least one visible file (not hidden, not trashed) |
| `carbonio_usage_files_active_users_last30d` | | Distinct editors of a version written in the last 30 days |
| `carbonio_usage_files_shares` | `permission`, `origin` | Direct shares. `permission`: `read_only`, `read_and_write`, `read_and_share`, `read_write_and_share`. `origin`: `share`, `invite` (created via a collaboration link) |
| `carbonio_usage_files_public_links` | `state`, `protected` | Public links of nodes that are not trashed (a link on a trashed node, or on a descendant of a trashed folder, is not counted). `state`: `active`, `expired`. `protected`: `true` when an access code is set |

## Counters

| Metric | Labels | Counted when |
| ------ | ------ | ------------ |
| `carbonio_files_uploads_total` | `kind`, `source` | An upload completes. `kind`: `new`, `version`, `overwrite` (only if the overwrite was written). `source`: `user` (`/upload`, `/upload-version`), `internal` (`/internal/accounts/{userId}/upload*`) |
| `carbonio_files_uploaded_bytes_total` | `kind`, `source` | Same points, by the size stored |
| `carbonio_files_downloads_total` | `source`, `scope` | The content stream has been opened in the storage (`single`) or the first entry of the archive has been opened (`zip`). `source`/`scope`: `user`/`single`, `user`/`zip`, `public_link`/`single`, `public_link`/`zip`, `internal`/`single`. `/check` endpoints, redirects, denied requests, an empty archive, a storage failure before the stream opens and a transfer pool rejection are not counted. A transfer interrupted after the stream opened is counted |
| `carbonio_files_invites_accepted_total` | | After the commit, a click on a collaboration link (`/invite/{id}`) created a direct share or changed an existing one (no share before, inherited share made direct, or different permissions). Repeated clicks that change nothing and clicks of the node owner are not counted. `createShare` is not counted here: see `carbonio_graphql_operations_seconds_count{field="createShare"}` |
