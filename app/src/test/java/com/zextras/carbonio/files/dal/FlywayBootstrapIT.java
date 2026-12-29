// SPDX-FileCopyrightText: 2026 Zextras <https://www.zextras.com>
//
// SPDX-License-Identifier: AGPL-3.0-only

package com.zextras.carbonio.files.dal;

import static org.assertj.core.api.Assertions.assertThat;

import com.zextras.carbonio.files.it.support.AbstractFilesIT;
import java.sql.Connection;
import java.sql.DatabaseMetaData;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * Out-of-process {@code @QuarkusIntegrationTest} (via {@link AbstractFilesIT}) proving the schema
 * history (V1..V11, ported verbatim from {@code core/}) boots cleanly under {@code quarkus-flyway}
 * against the real Postgres Testcontainer. Rewritten off the former {@code @Inject
 * Flyway}/{@code @Inject DataSource} (unavailable out-of-process) onto raw JDBC via {@link
 * AbstractFilesIT#jdbcConnection()} — migrations having applied at all is implicitly proven by the
 * launched app booting successfully (an out-of-process app that failed Flyway validation would
 * never come up for {@code @WithTestResource} to hand a port back), so this is now a boot-smoke
 * assertion on the resulting schema shape rather than a live {@code Flyway} bean inspection.
 */
class FlywayBootstrapIT extends AbstractFilesIT {

  @Test
  void flywayShouldMigrateSchemaUpToV17() throws Exception {
    try (Connection connection = jdbcConnection();
        PreparedStatement statement =
            connection.prepareStatement(
                "SELECT version FROM flyway_schema_history WHERE success = true"
                    + " ORDER BY installed_rank DESC LIMIT 1");
        ResultSet resultSet = statement.executeQuery()) {
      assertThat(resultSet.next()).as("at least one successful migration recorded").isTrue();
      assertThat(resultSet.getString(1)).isEqualTo("17");
    }
  }

  @Test
  void usageGaugeIndexesShouldBeValidAndMigrations15To17RecordedSuccessful() throws Exception {
    List<String> valid = new ArrayList<>();
    try (Connection connection = jdbcConnection();
        PreparedStatement statement =
            connection.prepareStatement(
                "SELECT c.relname FROM pg_index i JOIN pg_class c ON c.oid = i.indexrelid"
                    + " WHERE i.indisvalid AND c.relname IN ('revision_timestamp',"
                    + " 'node_active_file_owner_id', 'node_trashed_node_id')");
        ResultSet resultSet = statement.executeQuery()) {
      while (resultSet.next()) {
        valid.add(resultSet.getString(1));
      }
    }
    assertThat(valid)
        .containsExactlyInAnyOrder(
            "revision_timestamp", "node_active_file_owner_id", "node_trashed_node_id");
    List<String> recorded = new ArrayList<>();
    try (Connection connection = jdbcConnection();
        PreparedStatement statement =
            connection.prepareStatement(
                "SELECT version || ':' || success FROM flyway_schema_history"
                    + " WHERE version IN ('15', '16', '17') ORDER BY installed_rank");
        ResultSet resultSet = statement.executeQuery()) {
      while (resultSet.next()) {
        recorded.add(resultSet.getString(1));
      }
    }
    assertThat(recorded).containsExactly("15:true", "16:true", "17:true");
  }

  @Test
  void everyForeignKeyToNodeCascadesOnUpdateAndDelete() throws Exception {
    List<String> foreignKeys = new ArrayList<>();
    try (Connection connection = jdbcConnection();
        PreparedStatement statement =
            connection.prepareStatement(
                "SELECT c.conrelid::regclass::text || ' ' || c.confupdtype::text"
                    + " || c.confdeltype::text FROM pg_constraint c"
                    + " WHERE c.contype = 'f' AND c.confrelid = 'node'::regclass");
        ResultSet resultSet = statement.executeQuery()) {
      while (resultSet.next()) {
        foreignKeys.add(resultSet.getString(1));
      }
    }
    assertThat(foreignKeys)
        .containsExactlyInAnyOrder(
            "activity cc",
            "collaboration_link cc",
            "custom cc",
            "link cc",
            "revision cc",
            "share cc",
            "trashed cc");
  }

  @Test
  void legacyDatabaseSeededAtV9ByTheStackIsBaselinedFromDbInfo() throws Exception {
    try (Connection connection = jdbcConnection();
        PreparedStatement statement =
            connection.prepareStatement(
                "SELECT version FROM flyway_schema_history WHERE type = 'BASELINE'");
        ResultSet resultSet = statement.executeQuery()) {
      assertThat(resultSet.next()).as("baseline row recorded").isTrue();
      assertThat(resultSet.getString(1)).isEqualTo("9");
      assertThat(resultSet.next()).isFalse();
    }
  }

  @Test
  void dbInfoTableShouldNotExistBecauseV10DroppedIt() throws Exception {
    assertThat(tableExists("db_info")).isFalse();
  }

  @Test
  void nodeTableShouldExistFromV1Init() throws Exception {
    assertThat(tableExists("node")).isTrue();
  }

  private boolean tableExists(String tableName) throws Exception {
    try (Connection connection = jdbcConnection()) {
      DatabaseMetaData metaData = connection.getMetaData();
      try (ResultSet resultSet = metaData.getTables(null, null, tableName, null)) {
        return resultSet.next();
      }
    }
  }
}
