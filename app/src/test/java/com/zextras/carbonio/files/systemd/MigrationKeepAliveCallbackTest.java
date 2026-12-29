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
import javax.sql.DataSource;
import org.flywaydb.core.Flyway;
import org.flywaydb.core.api.callback.Callback;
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

  private static final class ThreadProbe implements Callback {

    private volatile boolean seen;

    @Override
    public boolean supports(Event event, Context context) {
      return event == Event.BEFORE_EACH_MIGRATE;
    }

    @Override
    public boolean canHandleInTransaction(Event event, Context context) {
      return true;
    }

    @Override
    public void handle(Event event, Context context) {
      seen |= !keepAliveThreads().isEmpty();
    }

    @Override
    public String getCallbackName() {
      return "ZThreadProbe";
    }

    boolean seen() {
      return seen;
    }
  }

  @Test
  void migrationRunsOnTheRecordedBackendAndThreadIsGoneAfterwards(@TempDir Path dir)
      throws Exception {
    DataSource dataSource = PostgresTestDatabases.create(postgres);
    Files.writeString(
        dir.resolve("V1__pid.sql"),
        "CREATE TABLE migration_backend AS SELECT pg_backend_pid() AS pid;\n");
    MigrationKeepAliveCallback callback = new MigrationKeepAliveCallback(() -> null);
    ThreadProbe probe = new ThreadProbe();

    Flyway.configure()
        .dataSource(dataSource)
        .locations("filesystem:" + dir)
        .callbacks(callback, probe)
        .load()
        .migrate();

    long migrationPid;
    try (Connection connection = dataSource.getConnection();
        Statement statement = connection.createStatement();
        ResultSet rs = statement.executeQuery("SELECT pid FROM migration_backend")) {
      rs.next();
      migrationPid = rs.getLong(1);
    }
    assertThat(migrationPid).isPositive().isEqualTo(callback.backendPid());
    assertThat(probe.seen()).isTrue();
    assertThat(keepAliveThreads()).isEmpty();
  }

  @Test
  void threadIsAliveWhileTheMigrationRunsAndStoppedWhenItFails(@TempDir Path dir) throws Exception {
    DataSource dataSource = PostgresTestDatabases.create(postgres);
    Files.writeString(dir.resolve("V1__bad.sql"), "SELECT * FROM table_that_does_not_exist;\n");
    ThreadProbe probe = new ThreadProbe();

    assertThatThrownBy(
            () ->
                Flyway.configure()
                    .dataSource(dataSource)
                    .locations("filesystem:" + dir)
                    .callbacks(new MigrationKeepAliveCallback(() -> null), probe)
                    .load()
                    .migrate())
        .isInstanceOf(FlywayMigrateException.class)
        .hasMessageContaining("table_that_does_not_exist");

    assertThat(probe.seen()).isTrue();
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
