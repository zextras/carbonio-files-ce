# Metrics

Scraped from `GET /internal/metrics`. The usage gauges are database-wide and refreshed every
`carbonio.metrics.usage.refresh-interval`; the counters are in-memory, start at 0 on every boot and
every series exists from startup.

## Usage gauges

| Metric | Labels | Meaning |
| ------ | ------ | ------- |
| `carbonio_usage_files_nodes` | `type` | Nodes by type, roots excluded |
| `carbonio_usage_files_bytes` | | Bytes of all stored versions, trash and closed accounts included |
| `carbonio_usage_files_owners` | | Distinct owners of at least one visible file (not hidden, not trashed) |
| `carbonio_usage_files_active_users_last30d` | | Distinct editors of a version written in the last 30 days |
| `carbonio_usage_files_shares` | `permission`, `origin` | Direct shares. `permission`: `read_only`, `read_and_write`, `read_and_share`, `read_write_and_share`, `other`. `origin`: `share`, `invite` (created via a collaboration link) |
| `carbonio_usage_files_public_links` | `state`, `protected` | Public links. `state`: `active`, `expired`. `protected`: `true` when an access code is set |

## Counters

| Metric | Labels | Counted when |
| ------ | ------ | ------------ |
| `carbonio_files_uploads_total` | `kind`, `source` | An upload completes. `kind`: `new`, `version`, `overwrite` (only if the overwrite was written). `source`: `user` (`/upload`, `/upload-version`), `internal` (`/internal/accounts/{userId}/upload*`) |
| `carbonio_files_uploaded_bytes_total` | `kind`, `source` | Same points, by the size stored |
| `carbonio_files_downloads_total` | `source`, `scope` | An authorized download starts streaming. `source`: `user`, `public_link`, `internal`. `scope`: `single`, `zip`. `/check` endpoints, redirects and denied requests are not counted |
| `carbonio_files_shares_granted_total` | `origin` | `share`: `createShare` succeeded. `invite`: a share was created or updated from a collaboration link (not when the owner opens it) |
