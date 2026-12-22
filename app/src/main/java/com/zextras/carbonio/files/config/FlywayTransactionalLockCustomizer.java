// SPDX-FileCopyrightText: 2026 Zextras <https://www.zextras.com>
//
// SPDX-License-Identifier: AGPL-3.0-only

package com.zextras.carbonio.files.config;

import com.zextras.carbonio.files.systemd.MigrationKeepAliveCallback;
import io.quarkus.flyway.FlywayConfigurationCustomizer;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import java.util.Arrays;
import javax.sql.DataSource;
import org.flywaydb.core.api.callback.Callback;
import org.flywaydb.core.api.configuration.FluentConfiguration;
import org.flywaydb.database.postgresql.PostgreSQLConfigurationExtension;

@ApplicationScoped
public class FlywayTransactionalLockCustomizer implements FlywayConfigurationCustomizer {

  @Inject DataSource dataSource;

  // CREATE INDEX CONCURRENTLY waits forever for the transaction that holds Flyway's default lock
  @Override
  public void customize(FluentConfiguration configuration) {
    configuration
        .getPluginRegister()
        .getExact(PostgreSQLConfigurationExtension.class)
        .setTransactionalLock(false);
    Callback[] existing = configuration.getCallbacks();
    Callback[] all = Arrays.copyOf(existing, existing.length + 1);
    all[existing.length] = new MigrationKeepAliveCallback(() -> dataSource);
    configuration.callbacks(all);
  }
}
