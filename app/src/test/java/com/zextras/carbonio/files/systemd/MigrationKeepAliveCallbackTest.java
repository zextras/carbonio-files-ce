// SPDX-FileCopyrightText: 2026 Zextras <https://www.zextras.com>
//
// SPDX-License-Identifier: AGPL-3.0-only

package com.zextras.carbonio.files.systemd;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import org.flywaydb.core.Flyway;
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

  private static Flyway flyway(Path dir, MigrationKeepAliveCallback callback) {
    return Flyway.configure()
        .dataSource(postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword())
        .locations("filesystem:" + dir)
        .callbacks(callback)
        .load();
  }

  @Test
  void migrationRunsOnTheRecordedBackendAndThreadIsGoneAfterwards(@TempDir Path dir)
      throws Exception {
    Files.writeString(
        dir.resolve("V1__sleep.sql"), "CREATE TABLE keepalive_a (id int);\nSELECT pg_sleep(4);\n");
    MigrationKeepAliveCallback callback = new MigrationKeepAliveCallback(() -> null);
    CompletableFuture<Void> migration =
        CompletableFuture.runAsync(() -> flyway(dir, callback).migrate());

    long sleeperPid = -1;
    boolean threadSeen = false;
    long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(20);
    try (Connection connection =
            DriverManager.getConnection(
                postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword());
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
  void threadIsStoppedWhenTheMigrationFails(@TempDir Path dir) throws Exception {
    Files.writeString(dir.resolve("V1__bad.sql"), "SELECT * FROM table_that_does_not_exist;\n");

    try {
      flyway(dir, new MigrationKeepAliveCallback(() -> null)).migrate();
    } catch (RuntimeException expected) {
      assertThat(expected).isNotNull();
    }

    assertThat(keepAliveThreads()).isEmpty();
  }

  @Test
  void migrationLessBootLeavesNoThread(@TempDir Path dir) {
    Flyway flyway = flyway(dir, new MigrationKeepAliveCallback(() -> null));

    flyway.migrate();
    flyway.migrate();

    assertThat(keepAliveThreads()).isEmpty();
  }
}
