// SPDX-FileCopyrightText: 2026 Zextras <https://www.zextras.com>
//
// SPDX-License-Identifier: AGPL-3.0-only

package com.zextras.carbonio.files.systemd;

import static org.assertj.core.api.Assertions.assertThat;

import com.zextras.carbonio.files.config.FlywayMigrationKeepAliveCustomizer;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.Statement;
import javax.sql.DataSource;
import org.flywaydb.core.Flyway;
import org.flywaydb.core.api.configuration.FluentConfiguration;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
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

  @Test
  void theIndexMigrationsRunWithTheKeepAliveCustomizerAndEndValidWithNoThreadLeft()
      throws Exception {
    DataSource dataSource = PostgresTestDatabases.create(postgres);
    FluentConfiguration configuration =
        Flyway.configure().dataSource(dataSource).locations("classpath:db/migration");
    new FlywayMigrationKeepAliveCustomizer(dataSource).customize(configuration);

    Flyway.configure()
        .dataSource(dataSource)
        .locations("classpath:db/migration")
        .target("14")
        .load()
        .migrate();
    configuration.load().migrate();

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
}
