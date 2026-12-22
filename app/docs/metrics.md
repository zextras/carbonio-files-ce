# Metrics

Scraped from `GET /internal/metrics`. The usage gauges are database-wide and refreshed every
`carbonio.metrics.usage.refresh-interval`; a gauge appears after its first successful refresh and
keeps its last value if a later refresh fails. The counters are in-memory, start at 0 on every boot
and every series exists from startup.

The endpoint negotiates the format with the `Accept` header: a Prometheus scrape (text 0.0.4, which
is also what Prometheus 3's default `Accept` gets) receives `text/plain; version=0.0.4`; a request
without `Accept` or with `*/*` receives OpenMetrics (`application/openmetrics-text`, `_total` on the
sample lines only, body ending with `# EOF`). Series names are the same in both.

## Usage gauges

| Metric | Labels | Meaning |
| ------ | ------ | ------- |
| `carbonio_usage_files_nodes` | `type`, `state` | Nodes by type (lowercase node type, root nodes excluded) and state. `state`: `active`, `trashed` (a trashed top node or any descendant of one). Nodes of closed accounts are included. Every type and state combination exists, at 0 when empty |
| `carbonio_usage_files_bytes` | | Bytes of all stored versions, trash and closed accounts included |
| `carbonio_usage_files_owners` | | Distinct owners of at least one visible file (not hidden, not trashed) |
| `carbonio_usage_files_active_writers_last30d` | | Distinct users who wrote a file version in the last 30 days (an internal upload counts the target account) |
| `carbonio_usage_files_shares` | `permission`, `origin` | Direct shares. `permission`: `read_only`, `read_and_write`, `read_and_share`, `read_write_and_share`. `origin`: `share`, `invite` (created via a collaboration link) |
| `carbonio_usage_files_public_links` | `state`, `protected` | Public links of nodes that are not trashed (a link on a trashed node, or on a descendant of a trashed folder, is not counted). `state`: `active`, `expired`. `protected`: `true` when an access code is set |

### Database cost

Migrations V15 to V17 add three indexes that keep the usage queries cheap on
large installs (10M nodes: owners 9 s to 0.1 s, writers 1.7 s to 0.1 s, links 0.6 s to 0.1 s warm):

- `revision_timestamp`, for the writers query;
- `node_active_file_owner_id`, a partial index over visible files, for the owners query;
- `node_trashed_node_id`, a partial index over trashed nodes (the top trashed node and its descendants), for the links query.

All usage queries share a 120 s timeout. Each index is built by a plain `CREATE INDEX IF NOT EXISTS`
in its own migration (V15, V16, V17), inside the migration transaction. While an index is being built,
writes on `node` or `revision` wait (seconds on 10M nodes); Files is stopped during its own upgrade
and is the only writer of its database, so this matters only on multi-node Advanced upgrades, for the
nodes that are still running. An interrupted build rolls back and leaves no index behind, so the next
start builds it again. Files runs as a systemd `Type=notify` service with `TimeoutStartSec=120s`
(`package/carbonio-files.service`); while the migrations run it keeps extending the start timeout as
long as Flyway progresses or the migration backend is working in PostgreSQL, and stops extending it
after 10 minutes without progress (a backend waiting on a lock does not count as working).

## Counters

| Metric | Labels | Counted when |
| ------ | ------ | ------------ |
| `carbonio_files_uploads_total` | `kind`, `source` | An upload completes. `kind`: `new`, `version`, `overwrite` (only if the overwrite was written). `source`: `user` (`/upload`, `/upload-version`), `internal` (`/internal/accounts/{userId}/upload*`) |
| `carbonio_files_uploaded_bytes_total` | `kind`, `source` | Same points, by the size stored |
| `carbonio_files_downloads_total` | `source`, `scope` | The content stream has been opened in the storage (`single`) or the first entry of the archive has been opened (`zip`). `source`/`scope`: `user`/`single`, `user`/`zip`, `public_link`/`single`, `public_link`/`zip`, `internal`/`single`. `/check` endpoints, redirects, denied requests, an empty archive, a storage failure before the stream opens and a transfer pool rejection are not counted. A transfer interrupted after the stream opened is counted |
| `carbonio_files_invites_accepted_total` | | After the commit, a click on a collaboration link (`/invite/{id}`) created a direct share or changed an existing one (no share before, inherited share made direct, or different permissions). Repeated clicks that change nothing and clicks of the node owner are not counted. Two concurrent clicks that both change the share may both be counted. `createShare` is not counted here: see `carbonio_graphql_operations_seconds_count{field="createShare"}` |

## Operational meters

Meters about what Files depends on. Like the counters above, they are in memory, per instance, and every
series below exists from startup, except where noted.

| Metric | Labels | Meaning |
| ------ | ------ | ------- |
| `carbonio_files_dependency_requests_seconds_*` | `dependency`, `operation`, `outcome` | Timer of the calls Files makes to an external service. `outcome`: `success`, `error` (any exception; a storage liveness check answering `ERROR` also counts as `error`) |
| `carbonio_files_blobs_pending_deletion` | | Tombstoned blobs waiting for the purge, as loaded by the last purge run (before it deleted them). Absent until the first purge run, which starts about 1 minute after boot; refreshed at every purge run |
| `carbonio_files_blobs_deleted_total` | `outcome` | Blobs by the result of a deletion attempt on the storage |
| `carbonio_files_transfer_rejected_total` | | Transfers refused (HTTP 503) because the transfer pool and its queue were full |
| `executor_*{name="carbonio.files.transfer"}` | | Standard Micrometer executor gauges of the transfer pool (`executor_pool_size_threads`, `executor_active_threads`, `executor_queued_tasks`, `executor_queue_remaining_tasks`, `executor_pool_max_threads`, ...) |

### Dependency requests

| `dependency` | `operation` | Call |
| ------------ | ----------- | ---- |
| `storage` | `upload` | Blob upload (POST and PUT) |
| `storage` | `download` | Blob download, timed until the stream is open: the transfer itself is not included, so a slow client does not show up here. It also records the existence check run after every new upload and version upload |
| `storage` | `copy` | Blob copy |
| `storage` | `delete` | Single blob delete |
| `storage` | `bulk_delete` | Bulk blob delete (purge, node and version deletion) |
| `storage` | `liveness` | Storage liveness check (health endpoints) |
| `preview` | `image_preview`, `image_thumbnail`, `pdf_preview`, `pdf_thumbnail`, `document_preview`, `document_thumbnail` | Fetch of that kind of preview, timed until the response is received (the stream is not included). Any failure counts as `error`, although Files answers it with a 404 |

### Blob deletion outcomes

Counted per blob. A blob that keeps failing is counted `failed` at every attempt.

| `outcome` | Meaning |
| --------- | ------- |
| `deleted` | The storage confirmed the deletion. It is counted before the tombstone is cleared: if clearing fails the purge retries the blob and it may be counted again |
| `failed` | The storage reported the blob as not deleted; the tombstone is kept and the purge retries it |
| `unknown` | The storage did not answer, or answered a null or malformed body: nothing is known about the batch, the tombstones are kept and no attempt is consumed |
| `abandoned` | The storage rejected the blob on the last allowed attempt (3): the tombstone is dropped and the blob stays orphaned on the storage |
