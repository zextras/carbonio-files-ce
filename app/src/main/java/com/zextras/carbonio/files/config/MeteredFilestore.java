// SPDX-FileCopyrightText: 2026 Zextras <https://www.zextras.com>
//
// SPDX-License-Identifier: AGPL-3.0-only

package com.zextras.carbonio.files.config;

import com.zextras.carbonio.files.metrics.DependencyRequests;
import com.zextras.filestore.api.Filestore;
import com.zextras.filestore.api.UploadResponse;
import com.zextras.filestore.model.BulkDeleteRequestItem;
import com.zextras.filestore.model.BulkDeleteResponseItem;
import com.zextras.filestore.model.Identifier;
import com.zextras.filestore.model.IdentifierType;
import io.micrometer.core.instrument.MeterRegistry;
import java.io.InputStream;
import java.util.List;

/**
 * Times every call to the storage as {@code
 * carbonio.files.dependency.requests{dependency=storage}}. A download is timed until the stream is
 * open, not until it has been read; a liveness check that answers {@code ERROR} counts as an error.
 */
public final class MeteredFilestore implements Filestore {

  public static final String DEPENDENCY = "storage";
  public static final List<String> OPERATIONS =
      List.of("upload", "download", "copy", "delete", "bulk_delete", "liveness");

  private final Filestore delegate;
  private final DependencyRequests requests;

  public MeteredFilestore(Filestore delegate, MeterRegistry registry) {
    this(delegate, requests(registry));
  }

  MeteredFilestore(Filestore delegate, DependencyRequests requests) {
    this.delegate = delegate;
    this.requests = requests;
  }

  public static DependencyRequests requests(MeterRegistry registry) {
    return new DependencyRequests(registry, DEPENDENCY, OPERATIONS);
  }

  @Override
  public UploadResponse uploadPost(Identifier identifier, InputStream in, long contentLength)
      throws Exception {
    return requests.time("upload", () -> delegate.uploadPost(identifier, in, contentLength));
  }

  @Override
  public UploadResponse uploadPut(Identifier identifier, InputStream in, long contentLength)
      throws Exception {
    return requests.time("upload", () -> delegate.uploadPut(identifier, in, contentLength));
  }

  @Override
  public void delete(Identifier identifier) throws Exception {
    requests.time(
        "delete",
        () -> {
          delegate.delete(identifier);
          return null;
        });
  }

  @Override
  public InputStream download(Identifier identifier) throws Exception {
    return requests.time("download", () -> delegate.download(identifier));
  }

  @Override
  public UploadResponse copy(Identifier source, Identifier destination, boolean override)
      throws Exception {
    return requests.time("copy", () -> delegate.copy(source, destination, override));
  }

  @Override
  public List<BulkDeleteResponseItem> bulkDelete(
      IdentifierType type, String accountId, List<BulkDeleteRequestItem> items) throws Exception {
    return requests.time("bulk_delete", () -> delegate.bulkDelete(type, accountId, items));
  }

  @Override
  public Liveness checkLiveness() {
    long start = System.nanoTime();
    Liveness liveness = Liveness.ERROR;
    try {
      liveness = delegate.checkLiveness();
      return liveness;
    } finally {
      requests.record("liveness", liveness == Liveness.OK, System.nanoTime() - start);
    }
  }
}
