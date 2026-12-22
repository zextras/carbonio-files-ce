// SPDX-FileCopyrightText: 2026 Zextras <https://www.zextras.com>
//
// SPDX-License-Identifier: AGPL-3.0-only

package com.zextras.carbonio.files.systemd;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;

import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import javax.sql.DataSource;
import org.flywaydb.core.Flyway;
import org.flywaydb.core.api.callback.Context;
import org.flywaydb.core.api.callback.Event;
import org.flywaydb.core.internal.exception.FlywayMigrateException;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.testcontainers.containers.PostgreSQLContainer;

class MigrationKeepAliveCallbackTest {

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

  private static List<String> keepAliveThreads() {
    return Thread.getAllStackTraces().keySet().stream()
        .map(Thread::getName)
        .filter(MigrationKeepAlive.THREAD_NAME::equals)
        .toList();
  }

  private static Flyway flyway(
      DataSource dataSource, Path dir, MigrationKeepAliveCallback callback) {
    return Flyway.configure()
        .dataSource(dataSource)
        .locations("filesystem:" + dir)
        .callbacks(callback)
        .load();
  }

  private static CompletableFuture<Boolean> watchForThread(AtomicBoolean done) {
    return CompletableFuture.supplyAsync(
        () -> {
          boolean seen = false;
          while (!done.get()) {
            seen |= !keepAliveThreads().isEmpty();
            try {
              Thread.sleep(25);
            } catch (InterruptedException e) {
              Thread.currentThread().interrupt();
              return seen;
            }
          }
          return seen;
        });
  }

  @Test
  void migrationRunsOnTheRecordedBackendAndThreadIsGoneAfterwards(@TempDir Path dir)
      throws Exception {
    DataSource dataSource = PostgresTestDatabases.create(postgres);
    Files.writeString(
        dir.resolve("V1__sleep.sql"), "CREATE TABLE keepalive_a (id int);\nSELECT pg_sleep(4);\n");
    MigrationKeepAliveCallback callback = new MigrationKeepAliveCallback(() -> null);
    CompletableFuture<Void> migration =
        CompletableFuture.runAsync(() -> flyway(dataSource, dir, callback).migrate());

    long sleeperPid = -1;
    boolean threadSeen = false;
    long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(20);
    try (Connection connection = dataSource.getConnection();
        Statement statement = connection.createStatement()) {
      while (sleeperPid < 0 && System.nanoTime() < deadline) {
        try (ResultSet rs =
            statement.executeQuery(
                "SELECT pid FROM pg_stat_activity WHERE query LIKE '%pg_sleep(4)%'"
                    + " AND pid <> pg_backend_pid() AND state = 'active'")) {
          if (rs.next()) {
            sleeperPid = rs.getLong(1);
          }
        }
        threadSeen |= !keepAliveThreads().isEmpty();
        Thread.sleep(50);
      }
    }
    migration.get(30, TimeUnit.SECONDS);

    assertThat(sleeperPid).isPositive().isEqualTo(callback.backendPid());
    assertThat(threadSeen).isTrue();
    assertThat(keepAliveThreads()).isEmpty();
  }

  @Test
  void threadIsAliveWhileTheMigrationRunsAndStoppedWhenItFails(@TempDir Path dir) throws Exception {
    DataSource dataSource = PostgresTestDatabases.create(postgres);
    Files.writeString(
        dir.resolve("V1__bad.sql"),
        "SELECT pg_sleep(2);\nSELECT * FROM table_that_does_not_exist;\n");
    AtomicBoolean done = new AtomicBoolean();
    CompletableFuture<Boolean> threadSeen = watchForThread(done);

    try {
      assertThatThrownBy(
              () -> flyway(dataSource, dir, new MigrationKeepAliveCallback(() -> null)).migrate())
          .isInstanceOf(FlywayMigrateException.class)
          .hasMessageContaining("table_that_does_not_exist");
    } finally {
      done.set(true);
    }

    assertThat(threadSeen.get(10, TimeUnit.SECONDS)).isTrue();
    assertThat(keepAliveThreads()).isEmpty();
  }

  @Test
  void migrationLessBootLeavesNoThread(@TempDir Path dir) throws Exception {
    Flyway flyway =
        flyway(
            PostgresTestDatabases.create(postgres),
            dir,
            new MigrationKeepAliveCallback(() -> null));

    flyway.migrate();
    flyway.migrate();

    assertThat(keepAliveThreads()).isEmpty();
  }

  @Test
  void beforeMigrateDoesNotRecordThePidOfFlywaysEventConnection() {
    MigrationKeepAliveCallback callback = new MigrationKeepAliveCallback(() -> null);
    Context context = mock(Context.class);

    callback.handle(Event.BEFORE_MIGRATE, context);
    try {
      verifyNoInteractions(context);
      assertThat(callback.backendPid()).isEqualTo(-1);
    } finally {
      callback.handle(Event.AFTER_MIGRATE, context);
    }
  }
}
