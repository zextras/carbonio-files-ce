// SPDX-FileCopyrightText: 2026 Zextras <https://www.zextras.com>
//
// SPDX-License-Identifier: AGPL-3.0-only

package com.zextras.carbonio.files.dal.repositories.impl;

import static org.assertj.core.api.Assertions.assertThat;

import com.zextras.carbonio.files.FilesStackTestResource;
import io.quarkus.narayana.jta.QuarkusTransaction;
import io.quarkus.test.common.QuarkusTestResource;
import io.quarkus.test.junit.QuarkusTest;
import jakarta.inject.Inject;
import jakarta.persistence.EntityManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import org.hibernate.Session;
import org.hibernate.SessionFactory;
import org.hibernate.resource.jdbc.spi.StatementInspector;
import org.junit.jupiter.api.Test;

@QuarkusTest
@QuarkusTestResource(FilesStackTestResource.class)
class UsageGaugeQueryPlanDalTest {

  @Inject EntityManager entityManager;

  private String hibernateSql(String jpql, String parameter, long value) {
    List<String> statements = new ArrayList<>();
    try (Session session =
        entityManager
            .getEntityManagerFactory()
            .unwrap(SessionFactory.class)
            .withOptions()
            .statementInspector(
                (StatementInspector)
                    sql -> {
                      statements.add(sql);
                      return sql;
                    })
            .openSession()) {
      session.createQuery(jpql, Object.class).setParameter(parameter, value).getSingleResult();
    }
    assertThat(statements).hasSize(1);
    return statements.get(0);
  }

  private String plan(String sql, Long parameter) {
    List<String> lines = new ArrayList<>();
    QuarkusTransaction.requiringNew()
        .run(
            () ->
                entityManager
                    .unwrap(Session.class)
                    .doWork(
                        connection -> {
                          try (Statement statement = connection.createStatement()) {
                            statement.execute("SET LOCAL enable_seqscan = off");
                          }
                          try (PreparedStatement statement =
                              connection.prepareStatement("EXPLAIN " + sql)) {
                            if (parameter != null) {
                              for (int i = 1;
                                  i <= statement.getParameterMetaData().getParameterCount();
                                  i++) {
                                statement.setLong(i, parameter);
                              }
                            }
                            try (ResultSet rs = statement.executeQuery()) {
                              while (rs.next()) {
                                lines.add(rs.getString(1));
                              }
                            }
                          }
                        }));
    return String.join("\n", lines);
  }

  @Test
  void givenTheOwnersGaugeQueryThePlanShouldUseTheActiveFileOwnerIndex() {
    assertThat(plan(NodeRepositoryImpl.COUNT_FILE_OWNERS_SQL, null))
        .contains("node_active_file_owner_id");
  }

  @Test
  void givenTheLinksGaugeQueryThePlanShouldUseTheTrashedNodeIndex() {
    String sql =
        hibernateSql(
            LinkRepositoryImpl.COUNT_BY_STATE_AND_PROTECTION_JPQL,
            "now",
            System.currentTimeMillis());

    assertThat(plan(sql, System.currentTimeMillis())).contains("node_trashed_node_id");
  }

  @Test
  void givenTheWritersGaugeQueryThePlanShouldUseTheRevisionTimestampIndex() {
    long since = System.currentTimeMillis() - 30L * 24 * 3_600_000;
    String sql = hibernateSql(FileVersionRepositoryImpl.COUNT_EDITORS_SINCE_JPQL, "since", since);

    assertThat(plan(sql, since)).contains("revision_timestamp");
  }
}
