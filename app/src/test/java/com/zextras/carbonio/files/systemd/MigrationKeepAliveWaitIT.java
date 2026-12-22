// SPDX-FileCopyrightText: 2026 Zextras <https://www.zextras.com>
//
// SPDX-License-Identifier: AGPL-3.0-only

package com.zextras.carbonio.files.systemd;

import static org.assertj.core.api.Assertions.assertThat;

import com.zextras.carbonio.files.config.FlywayMigrationKeepAliveCustomizer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;
import javax.sql.DataSource;
import org.flywaydb.core.Flyway;
import org.flywaydb.core.api.callback.Callback;
import org.flywaydb.core.api.configuration.FluentConfiguration;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.testcontainers.containers.PostgreSQLContainer;

class MigrationKeepAliveWaitIT {

  private static PostgreSQLContainer<?> postgres;

  @BeforeAll
  static void startPostgres() {
    postgres = new PostgreSQLContainer<>("postgres:16");
    postgres.start();
  }

  @AfterAll
  static void stopPostgres() {
    postgres.stop();
  }

  private static long keepAliveThreads() {
    return Thread.getAllStackTraces().keySet().stream()
        .filter(thread -> MigrationKeepAlive.THREAD_NAME.equals(thread.getName()))
        .count();
  }

  private static void await(String what, BooleanSupplier condition) throws InterruptedException {
    long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(60);
    while (!condition.getAsBoolean()) {
      if (System.nanoTime() > deadline) {
        throw new AssertionError("Timed out waiting for " + what);
      }
      Thread.sleep(50);
    }
  }

  private static boolean backendRunning(DataSource dataSource, String queryText, String waitType) {
    try (Connection connection = dataSource.getConnection();
        Statement statement = connection.createStatement();
        ResultSet rs =
            statement.executeQuery(
                "SELECT 1 FROM pg_stat_activity WHERE state = 'active' AND pid <> pg_backend_pid()"
                    + " AND query LIKE '%"
                    + queryText
                    + "%' AND wait_event_type "
                    + waitType)) {
      return rs.next();
    } catch (Exception e) {
      throw new IllegalStateException(e);
    }
  }

  private static MigrationKeepAliveCallback callbackOf(FluentConfiguration configuration) {
    Callback[] callbacks = configuration.getCallbacks();
    return (MigrationKeepAliveCallback) callbacks[callbacks.length - 1];
  }

  @Test
  void anIndexBuildWaitingForALockIsNotAliveAndEndsValidOnceTheLockIsReleased() throws Exception {
    DataSource dataSource = PostgresTestDatabases.create(postgres);
    FluentConfiguration configuration =
        Flyway.configure().dataSource(dataSource).locations("classpath:db/migration");
    new FlywayMigrationKeepAliveCustomizer(dataSource).customize(configuration);
    MigrationKeepAliveCallback callback = callbackOf(configuration);

    Flyway.configure()
        .dataSource(dataSource)
        .locations("classpath:db/migration")
        .target("14")
        .load()
        .migrate();

    CompletableFuture<Void> migration;
    try (Connection blocker = dataSource.getConnection()) {
      blocker.setAutoCommit(false);
      try (Statement statement = blocker.createStatement()) {
        statement.execute("LOCK TABLE revision IN ROW EXCLUSIVE MODE");
      }

      migration = CompletableFuture.runAsync(() -> configuration.load().migrate());
      await(
          "the index build to wait for the lock",
          () -> backendRunning(dataSource, "CREATE INDEX", "= 'Lock'"));

      assertThat(callback.backendPid()).isPositive();
      assertThat(MigrationKeepAlive.isBackendActive(dataSource, callback.backendPid())).isFalse();
      assertThat(keepAliveThreads()).isEqualTo(1);
      assertThat(migration).isNotDone();

      blocker.commit();
    }
    migration.get(60, TimeUnit.SECONDS);

    try (Connection connection = dataSource.getConnection();
        Statement statement = connection.createStatement();
        ResultSet rs =
            statement.executeQuery(
                "SELECT count(*) FROM pg_index i JOIN pg_class c ON c.oid = i.indexrelid"
                    + " WHERE i.indisvalid AND c.relname IN ('revision_timestamp',"
                    + " 'node_active_file_owner_id', 'node_trashed_node_id')")) {
      rs.next();
      assertThat(rs.getInt(1)).isEqualTo(3);
    }
    assertThat(keepAliveThreads()).isZero();
  }

  @Test
  void aStatementThatIsRunningIsAlive(@TempDir Path dir) throws Exception {
    DataSource dataSource = PostgresTestDatabases.create(postgres);
    Files.writeString(
        dir.resolve("V1__busy.sql"),
        "SELECT count(*) FROM generate_series(1, 300000000) AS busy_probe;\n");
    FluentConfiguration configuration =
        Flyway.configure().dataSource(dataSource).locations("filesystem:" + dir);
    new FlywayMigrationKeepAliveCustomizer(dataSource).customize(configuration);
    MigrationKeepAliveCallback callback = callbackOf(configuration);

    CompletableFuture<Void> migration =
        CompletableFuture.runAsync(() -> configuration.load().migrate());
    await(
        "the statement to run",
        () -> backendRunning(dataSource, "SELECT count(*) FROM generate_series", "IS NULL"));

    boolean alive = MigrationKeepAlive.isBackendActive(dataSource, callback.backendPid());
    migration.get(120, TimeUnit.SECONDS);

    assertThat(alive).isTrue();
    assertThat(keepAliveThreads()).isZero();
  }
}
