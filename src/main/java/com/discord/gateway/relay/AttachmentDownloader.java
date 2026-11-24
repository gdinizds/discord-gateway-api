package com.discord.gateway.relay;

import java.io.IOException;
import java.io.InputStream;

@FunctionalInterface
public interface AttachmentDownloader {
    InputStream download(String url) throws IOException;

    default DownloadedAttachment downloadWithMetadata(String url) throws IOException {
        return new DownloadedAttachment(download(url), -1L);
    }

    record DownloadedAttachment(InputStream stream, long contentLength) implements AutoCloseable {
        @Override
        public void close() throws IOException {
            if (stream != null) {
                stream.close();
            }
        }
    }
}
