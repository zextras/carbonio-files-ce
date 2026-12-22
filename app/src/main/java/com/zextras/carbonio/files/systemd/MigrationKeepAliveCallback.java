// SPDX-FileCopyrightText: 2026 Zextras <https://www.zextras.com>
//
// SPDX-License-Identifier: AGPL-3.0-only

package com.zextras.carbonio.files.systemd;

import java.sql.ResultSet;
import java.sql.Statement;
import java.util.function.Supplier;
import javax.sql.DataSource;
import org.flywaydb.core.api.MigrationInfo;
import org.flywaydb.core.api.callback.Callback;
import org.flywaydb.core.api.callback.Context;
import org.flywaydb.core.api.callback.Event;
import org.jboss.logging.Logger;

public class MigrationKeepAliveCallback implements Callback {

  private static final Logger LOG = Logger.getLogger(MigrationKeepAliveCallback.class);

  private final Supplier<DataSource> dataSource;
  private final MigrationProgress progress = new MigrationProgress();
  private MigrationKeepAlive keepAlive;

  public MigrationKeepAliveCallback(Supplier<DataSource> dataSource) {
    this.dataSource = dataSource;
  }

  @Override
  public boolean supports(Event event, Context context) {
    return switch (event) {
      case BEFORE_MIGRATE,
          BEFORE_EACH_MIGRATE,
          AFTER_EACH_MIGRATE,
          AFTER_MIGRATE,
          AFTER_MIGRATE_ERROR,
          AFTER_MIGRATE_OPERATION_FINISH ->
          true;
      default -> false;
    };
  }

  @Override
  public boolean canHandleInTransaction(Event event, Context context) {
    return true;
  }

  @Override
  public synchronized void handle(Event event, Context context) {
    switch (event) {
      case BEFORE_MIGRATE -> {
        recordBackendPid(context);
        progress.tick("Starting database migrations");
        stop();
        keepAlive = MigrationKeepAlive.systemd(dataSource.get(), progress);
        keepAlive.start();
      }
      case BEFORE_EACH_MIGRATE -> {
        recordBackendPid(context);
        progress.tick("Migrating " + describe(context));
      }
      case AFTER_EACH_MIGRATE -> progress.tick("Migrated " + describe(context));
      default -> stop();
    }
  }

  long backendPid() {
    return progress.backendPid();
  }

  @Override
  public String getCallbackName() {
    return "FilesMigrationKeepAlive";
  }

  private void stop() {
    if (keepAlive != null) {
      keepAlive.stop();
      keepAlive = null;
    }
  }

  private static String describe(Context context) {
    MigrationInfo info = context.getMigrationInfo();
    return info == null ? "migration" : info.getVersion() + " (" + info.getDescription() + ")";
  }

  private void recordBackendPid(Context context) {
    try (Statement statement = context.getConnection().createStatement();
        ResultSet rs = statement.executeQuery("SELECT pg_backend_pid()")) {
      if (rs.next()) {
        progress.backendPid(rs.getLong(1));
      }
    } catch (Exception e) {
      LOG.debug("Cannot read the migration backend pid: " + e);
    }
  }
}
