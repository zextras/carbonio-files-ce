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
| `carbonio_usage_files_shares` | `permission`, `origin` | Direct shares. `permission`: `read_only`, `read_and_write`, `read_and_share`, `read_write_and_share`. `origin`: `share`, `invite` (created via a collaboration link) |
| `carbonio_usage_files_public_links` | `state`, `protected` | Public links. `state`: `active`, `expired`. `protected`: `true` when an access code is set |

## Counters

| Metric | Labels | Counted when |
| ------ | ------ | ------------ |
| `carbonio_files_uploads_total` | `kind`, `source` | An upload completes. `kind`: `new`, `version`, `overwrite` (only if the overwrite was written). `source`: `user` (`/upload`, `/upload-version`), `internal` (`/internal/accounts/{userId}/upload*`) |
| `carbonio_files_uploaded_bytes_total` | `kind`, `source` | Same points, by the size stored |
| `carbonio_files_downloads_total` | `source`, `scope` | An authorized download starts streaming. `source`: `user`, `public_link`, `internal`. `scope`: `single`, `zip`. `/check` endpoints, redirects and denied requests are not counted |
| `carbonio_files_shares_granted_total` | `origin` | `share`: `createShare` succeeded. `invite`: a share was created or updated from a collaboration link (not when the owner opens it) |

## Operational meters

Meters about what Files depends on. Like the counters above, they are in memory, per instance, and every
series below exists from startup, except where noted.

| Metric | Labels | Meaning |
| ------ | ------ | ------- |
| `carbonio_files_dependency_requests_seconds_*` | `dependency`, `operation`, `outcome` | Timer of the calls Files makes to an external service. `outcome`: `success`, `error` (any exception; a storage liveness check answering `ERROR` also counts as `error`) |
| `carbonio_files_blobs_pending_deletion` | | Tombstoned blobs waiting for the purge, as loaded by the last purge run (before it deleted them). Absent until the first purge run (30 minutes after boot by default) |
| `carbonio_files_blobs_deleted_total` | `outcome` | Blobs by the result of a deletion attempt on the storage |
| `carbonio_files_transfer_rejected_total` | | Transfers refused (HTTP 503) because the transfer pool and its queue were full |
| `executor_*{name="carbonio.files.transfer"}` | | Standard Micrometer executor gauges of the transfer pool (`executor_pool_size_threads`, `executor_active_threads`, `executor_queued_tasks`, `executor_queue_remaining_tasks`, `executor_pool_max_threads`, ...) |

### Dependency requests

| `dependency` | `operation` | Call |
| ------------ | ----------- | ---- |
| `storage` | `upload` | Blob upload (POST and PUT) |
| `storage` | `download` | Blob download, timed until the stream is open: the transfer itself is not included, so a slow client does not show up here |
| `storage` | `copy` | Blob copy |
| `storage` | `delete` | Single blob delete |
| `storage` | `bulk_delete` | Bulk blob delete (purge, node and version deletion) |
| `storage` | `liveness` | Storage liveness check (health endpoints) |
| `preview` | `image_preview`, `image_thumbnail`, `pdf_preview`, `pdf_thumbnail`, `document_preview`, `document_thumbnail` | Fetch of that kind of preview, timed until the response is received (the stream is not included). Any failure counts as `error`, although Files answers it with a 404 |

### Blob deletion outcomes

Counted per blob. A blob that keeps failing is counted `failed` at every attempt.

| `outcome` | Meaning |
| --------- | ------- |
| `deleted` | The storage confirmed the deletion and the tombstone was cleared |
| `failed` | The storage reported the blob as not deleted; the tombstone is kept and the purge retries it |
| `unknown` | The storage did not answer, or answered a null or malformed body: nothing is known about the batch, the tombstones are kept and no attempt is consumed |
| `abandoned` | The storage rejected the blob on the last allowed attempt (3): the tombstone is dropped and the blob stays orphaned on the storage |
