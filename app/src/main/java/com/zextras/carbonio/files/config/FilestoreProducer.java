// SPDX-FileCopyrightText: 2022 Zextras <https://www.zextras.com>
//
// SPDX-License-Identifier: AGPL-3.0-only

package com.zextras.carbonio.files.config;

import com.zextras.carbonio.files.Constants;
import com.zextras.carbonio.files.metrics.DependencyRequests;
import com.zextras.carbonio.quarkus.extensions.bootstrap.NetworkingConfigService;
import com.zextras.filestore.api.Filestore;
import com.zextras.storages.api.StoragesClient;
import com.zextras.storages.internal.client.StoragesClientImp;
import io.micrometer.core.instrument.MeterRegistry;
import io.quarkus.runtime.Startup;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.enterprise.inject.Produces;
import jakarta.inject.Inject;
import java.io.IOException;
import java.time.Duration;
import okhttp3.Interceptor;
import okhttp3.OkHttpClient;
import okhttp3.Response;
import okhttp3.internal.connection.RealConnection;

/**
 * CDI producer for the {@link Filestore} blob-store client. Mirrors the legacy Guice {@code
 * FilesModule.provideFileStore}: it builds a {@link StoragesClient} pointed at the
 * carbonio-storages mesh upstream ({@code http://<host>:<port>}), reading host/port from the {@link
 * NetworkingConfigService} ({@code networking-config.carbonio.storages.*}, defaults declared in
 * {@code application.properties}: {@code 127.78.0.2:20002}, the mesh IP + storages upstream port
 * from {@code package/carbonio-files.hcl}).
 *
 * <p>The produced bean is injected into {@code NodeDataFetcher} for blob bulk-delete. In the
 * acceptance suite (P3f) this URL is pointed at a stub.
 */
// @Startup on the class, not on the producer: Quarkus would build this client even when Advanced
// overrides the Filestore, while the storage series must exist from boot in both.
@Startup
@ApplicationScoped
public class FilestoreProducer {

  private final NetworkingConfigService networkingConfig;

  private final DependencyRequests storageRequests;

  @Inject
  public FilestoreProducer(NetworkingConfigService networkingConfig, MeterRegistry meterRegistry) {
    this.networkingConfig = networkingConfig;
    this.storageRequests = MeteredFilestore.requests(meterRegistry);
  }

  @Produces
  @ApplicationScoped
  public Filestore produceFilestore() {
    String host =
        networkingConfig
            .get(Constants.Config.Storages.HOST_PROPERTY)
            .orElse(Constants.Config.Storages.DEFAULT_HOST);
    String port =
        networkingConfig
            .get(Constants.Config.Storages.PORT_PROPERTY)
            .orElse(String.valueOf(Constants.Config.Storages.DEFAULT_PORT));

    String storagesUrl =
        String.format("%s://%s:%s", Constants.Config.Storages.DEFAULT_PROTOCOL, host, port);

    return new MeteredFilestore(
        StoragesClientImp.atUrl(storagesUrl, storagesHttpClient()), storageRequests);
  }

  // Copy and bulk delete answer only when the whole work is done: the only limit is one hour of
  // silence, which frees the thread from a dead storage.
  static OkHttpClient.Builder storagesHttpClient() {
    return new OkHttpClient.Builder()
        .connectTimeout(Duration.ZERO)
        .readTimeout(Duration.ofHours(1))
        .writeTimeout(Duration.ZERO)
        .callTimeout(Duration.ZERO)
        .addNetworkInterceptor(FilestoreProducer::dropFailedConnection);
  }

  // okhttp hands out a never-successful pooled connection unchecked: closing its socket is not
  // enough.
  static Response dropFailedConnection(Interceptor.Chain chain) throws IOException {
    try {
      return chain.proceed(chain.request());
    } catch (IOException | RuntimeException e) {
      ((RealConnection) chain.connection()).noNewExchanges();
      throw e;
    }
  }
}
