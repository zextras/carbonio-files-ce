# Default Configuration

<!-- hand-written: start -->
## Sidecar Config

Overridable by `/etc/zextras/service-discover/carbonio-files.env`, one `KEY=value` per line.
Invalid values are ignored and the default is used.
The service-discover hcl is generated from a packaged template by `carbonio-files-setup`, which applies the changes: do not edit the hcl by hand.

| Key | Default | Description |
| --- | ------- | ----------- |
| `CHECK_TIMEOUT` | `1s` | Timeout of the Consul health check |
| `CHECK_INTERVAL` | `5s` | Interval between two Consul health checks |
<!-- hand-written: end -->

## Networking Config

Overridable by `/etc/carbonio/files/config.properties`

Keys are written without the `networking-config.` prefix.

| Key | Default | Description |
| --- | ------- | ----------- |
| `carbonio.docs-connector.host` | `127.78.0.2` | Host of the carbonio-docs-connector upstream (sidecar) |
| `carbonio.docs-connector.port` | `20005` | Port of the carbonio-docs-connector upstream (sidecar) |
| `carbonio.files.enable-notifications` | `true` | Enables new-share/added-node/removed-node notifications |
| `carbonio.mailbox.host` | `127.78.0.2` | Host of the carbonio-mailbox upstream (sidecar) |
| `carbonio.mailbox.port` | `20004` | Port of the carbonio-mailbox upstream (sidecar) |
| `carbonio.message-broker.host` | `127.78.0.2` | Host of the carbonio-message-broker upstream (sidecar) |
| `carbonio.message-broker.port` | `20006` | Port of the carbonio-message-broker upstream (sidecar) |
| `carbonio.postgresql.host` | `127.78.0.2` | Host of the PostgreSQL upstream (sidecar) |
| `carbonio.postgresql.port` | `20000` | Port of the PostgreSQL upstream (sidecar) |
| `carbonio.preview.host` | `127.78.0.2` | Host of the carbonio-preview upstream (sidecar) |
| `carbonio.preview.port` | `20003` | Port of the carbonio-preview upstream (sidecar) |
| `carbonio.service-discover.host` | `127.0.0.1` | Host of the Consul service-discover agent |
| `carbonio.service-discover.port` | `8500` | Port of the Consul service-discover agent |
| `carbonio.service.host` | `127.78.0.2` | Host of the carbonio-files REST/GraphQL service |
| `carbonio.service.port` | `10000` | Port of the carbonio-files REST/GraphQL service |
| `carbonio.storages.host` | `127.78.0.2` | Host of the carbonio-storages upstream (blob store) |
| `carbonio.storages.port` | `20002` | Port of the carbonio-storages upstream (blob store) |
| `carbonio.user-management.host` | `127.78.0.2` | Host of the carbonio-user-management upstream (sidecar) |
| `carbonio.user-management.port` | `20001` | Port of the carbonio-user-management upstream (sidecar) |

### Other keys in `/etc/carbonio/files/config.properties`

Any other key is passed to Quarkus unchanged, with precedence over `application.properties`; environment variables and `-D` still win. A restart is needed.

Keys that cannot be applied are ignored, with a warning in the journal: blank values, `carbonio.*` keys not declared above, keys written with the `networking-config.` prefix, profile-specific keys (`%...`), `application-config.*` (Consul KV) and `hierarchical-config.*` (admin panel).

Keys the bootstrap derives are ignored only when it derives them; otherwise the value in this file applies:

- `quarkus.http.host` and `quarkus.http.port`, from `carbonio.service.host` and `carbonio.service.port`;
- `quarkus.thread-pool.max-threads`, `quarkus.thread-pool.queue-size`, `quarkus.http.limits.max-connections` and `quarkus.http.idle-timeout`, from the Consul KV keys `carbonio-files/server/*` when set;
- when the database extension is installed, `quarkus.datasource.db-kind`, `jdbc.url`, `username` and `password` are always derived; the pool keys (`jdbc.min-size`, `jdbc.max-size`, `jdbc.max-lifetime`, `jdbc.idle-removal-interval`, `jdbc.leak-detection-interval`, `jdbc.foreground-validation-interval`) only when the matching Consul KV `db-pool-*` keys are set.

#### Logging

| Key | Default | If not set | Description |
| --- | ------- | ---------- | ----------- |
| `quarkus.log.level` | `INFO` |  | Root log level: OFF, FATAL, ERROR, WARN, INFO, DEBUG, TRACE or ALL |
| `quarkus.log.category."<logger>".level` | *(not set)* | Quarkus default | Level of one logger and its children. Example: quarkus.log.category."com.zextras".level=DEBUG |
| `quarkus.log.console.format` | `%d{yyyy-MM-dd HH:mm:ss,SSS} %-5p [%c] (%t) %s%e%n` |  | Format of the lines written to stdout (journald); %d{...} sets the date and time |
| `quarkus.log.file.enabled` | `false` |  | Also write the log to a file |
| `quarkus.log.file.path` | `quarkus.log` |  | Log file path, relative to the working directory of the service unless absolute |
| `quarkus.log.file.rotation.max-file-size` | `10M` |  | Size at which the log file is rotated |
| `quarkus.log.file.rotation.max-backup-index` | `5` |  | Number of rotated log files kept |

`quarkus.log.min-level` is a build-time property (`DEBUG`): levels below it are compiled out, so enabling lower levels needs a rebuild.

Logs go to stdout and are collected by journald: `journalctl -u carbonio-files`.

To set logging through environment variables instead, create a separately named systemd drop-in, `/etc/systemd/system/carbonio-files.service.d/90-logging.conf`:

```ini
[Service]
Environment=QUARKUS_LOG_LEVEL=DEBUG
```

Write every `%` as `%%`, then run `systemctl daemon-reload` and restart the service. Do not use `override.conf`: `--setup` rewrites it with the Consul token.

## Application Config

Overridable by Consul KV

| Key | Default | If not set | Description |
| --- | ------- | ---------- | ----------- |
| `carbonio-files/database/credentials/db-name` | *(not set)* | Crashes; but always set by database bootstrap |  |
| `carbonio-files/database/credentials/db-password` | *(not set)* | Crashes; but always set by database bootstrap |  |
| `carbonio-files/database/credentials/db-username` | *(not set)* | Crashes; but always set by database bootstrap |  |
| `carbonio-files/database/db-pool-foreground-validation` | *(not set)* | 500ms (foreground validation enabled by default) | Idle time in milliseconds after which a connection is validated when borrowed |
| `carbonio-files/database/db-pool-idle-timeout` | *(not set)* | Quarkus default: 5 minutes | Interval at which idle pooled connections are removed, in milliseconds |
| `carbonio-files/database/db-pool-leak-detection` | *(not set)* | Quarkus default: disabled | Interval after which a connection held too long is reported as leaked, in milliseconds |
| `carbonio-files/database/db-pool-max-lifetime` | *(not set)* | Quarkus default: no limit | Max lifetime of a pooled connection, in milliseconds |
| `carbonio-files/database/db-pool-max-size` | *(not set)* | Quarkus default: 50 | Max connections in the database pool |
| `carbonio-files/database/db-pool-min-size` | *(not set)* | Quarkus default: 0 | Min connections kept open in the database pool |
| `carbonio-files/max-downloadable-size-in-mb` | *(not set)* | no limit | Max downloadable file size in MB |
| `carbonio-files/max-number-of-versions` | `30` |  | Max number of kept versions for a file (see also max-number-of-keep-versions) |
| `carbonio-files/max-uploadable-size-in-mb` | *(not set)* | no limit | Max uploadable file size in MB |
| `carbonio-files/server/idle-timeout` | *(not set)* | Quarkus default: 30 minutes | Idle HTTP connection timeout, in seconds |
| `carbonio-files/server/max-connections` | *(not set)* | Quarkus default: no limit | Max concurrent HTTP connections accepted by the server |
| `carbonio-files/server/max-threads` | *(not set)* | Quarkus default: max(8 x CPUs, 200) | Max threads of the Quarkus worker pool that runs blocking HTTP endpoints and GraphQL; service-specific pools are not affected |
| `carbonio-files/server/queue-size` | *(not set)* | Quarkus default: unbounded | Max requests queued waiting for a Quarkus worker thread; service-specific pools are not affected |
| `carbonio-files/transfer/max-threads` | `64` |  | Threads of the transfer pool. The pool runs the REST byte transfers (upload, upload-version, downloads: single, zip, public, /internal accounts GetFile/PutFile, preview streaming, /upload-to) and the long GraphQL blob mutations (copyNodes, cloneVersion, transferOwnership). One thread per operation for its whole duration; an operation that finds all threads busy waits in the queue. Not the Quarkus worker pool (server/max-threads) |
| `carbonio-files/transfer/queue-size` | `256` |  | Operations that can wait for a free transfer-pool thread (see transfer/max-threads). When threads and queue are both full a new one is answered with 503 |

