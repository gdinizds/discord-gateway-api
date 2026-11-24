package com.discord.gateway.unit;

import com.discord.gateway.domain.GuildConfig;
import com.discord.gateway.domain.GuildParam;
import com.discord.gateway.model.AttachmentRelayException;
import com.discord.gateway.relay.AttachmentRelayService;
import com.discord.gateway.repository.GuildConfigRepository;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.ArgumentCaptor;
import software.amazon.awssdk.core.sync.RequestBody;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.model.PutObjectRequest;

import java.io.ByteArrayInputStream;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.assertThatNoException;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.verify;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class AttachmentSizeLimitTest {

    @Mock GuildConfigRepository guildConfigRepository;
    @Mock S3Client s3Client;

    AttachmentRelayService relayService;

    private static final long DEFAULT_MAX = 26_214_400L; // 25 MB

    @BeforeEach
    void setUp() {
        when(guildConfigRepository.findByGuildIdAndParam(anyString(), any())).thenReturn(Optional.empty());
        relayService = new AttachmentRelayService(
                url -> new ByteArrayInputStream("bytes".getBytes()),
                s3Client,
                CircuitBreaker.ofDefaults("garage-test"),
                guildConfigRepository,
                new SimpleMeterRegistry(),
                DEFAULT_MAX,
                "discord-attachments",
                "http://192.168.10.96");
    }

    @Test
    void attachmentBelowGlobalLimitSucceeds() {
        assertThatNoException().isThrownBy(() ->
                relayService.relay("http://cdn.discord.com/file.txt", "file.txt",
                        DEFAULT_MAX - 1, "guild-1", "msg-1", 0L));
    }

    @Test
    void attachmentAtGlobalLimitIsRejected() {
        assertThatThrownBy(() ->
                relayService.relay("http://cdn.discord.com/huge.bin", "huge.bin",
                        DEFAULT_MAX + 1, "guild-1", "msg-1", 0L))
                .isInstanceOf(AttachmentRelayException.class)
                .hasMessageContaining("exceeds");
    }

    @Test
    void attachmentAboveGuildSpecificLimitIsRejected() {
        long guildMax = 5_242_880L; // 5 MB
        var config = new GuildConfig("guild-special", GuildParam.MAX_ATTACHMENT_SIZE_BYTES, String.valueOf(guildMax));
        when(guildConfigRepository.findByGuildIdAndParam("guild-special", GuildParam.MAX_ATTACHMENT_SIZE_BYTES))
                .thenReturn(Optional.of(config));

        assertThatThrownBy(() ->
                relayService.relay("http://cdn.discord.com/medium.png", "medium.png",
                        guildMax + 1, "guild-special", "msg-2", 0L))
                .isInstanceOf(AttachmentRelayException.class)
                .hasMessageContaining("exceeds");
    }

    @Test
    void attachmentBelowGuildSpecificLimitSucceeds() {
        long guildMax = 5_242_880L;
        var config = new GuildConfig("guild-special", GuildParam.MAX_ATTACHMENT_SIZE_BYTES, String.valueOf(guildMax));
        when(guildConfigRepository.findByGuildIdAndParam("guild-special", GuildParam.MAX_ATTACHMENT_SIZE_BYTES))
                .thenReturn(Optional.of(config));

        assertThatNoException().isThrownBy(() ->
                relayService.relay("http://cdn.discord.com/small.png", "small.png",
                        100L, "guild-special", "msg-3", 0L));
    }

    @Test
    void tierLimitUsedWhenNoDbConfigAndAboveDefault() {
        long tierMax = 52_428_800L; // 50 MB (boost tier 2)
        // file is 30 MB — above the 25 MB default but within tier limit
        assertThatNoException().isThrownBy(() ->
                relayService.relay("http://cdn.discord.com/large.mp4", "large.mp4",
                        DEFAULT_MAX + 1_000_000, "guild-tier2", "msg-4", tierMax));
    }

    @Test
    void tierLimitRejectedWhenExceeded() {
        long tierMax = 31_457_280L; // 30 MB
        assertThatThrownBy(() ->
                relayService.relay("http://cdn.discord.com/toobig.mp4", "toobig.mp4",
                        tierMax + 1, "guild-tier1", "msg-5", tierMax))
                .isInstanceOf(AttachmentRelayException.class)
                .hasMessageContaining("exceeds");
    }

    @Test
    void dbConfigOverridesTierLimit() {
        long tierMax = 52_428_800L; // 50 MB tier
        long dbMax   = 5_242_880L;  // 5 MB admin override — stricter
        var config = new GuildConfig("guild-restricted", GuildParam.MAX_ATTACHMENT_SIZE_BYTES, String.valueOf(dbMax));
        when(guildConfigRepository.findByGuildIdAndParam("guild-restricted", GuildParam.MAX_ATTACHMENT_SIZE_BYTES))
                .thenReturn(Optional.of(config));

        assertThatThrownBy(() ->
                relayService.relay("http://cdn.discord.com/medium.mp4", "medium.mp4",
                        dbMax + 1, "guild-restricted", "msg-6", tierMax))
                .isInstanceOf(AttachmentRelayException.class)
                .hasMessageContaining("exceeds");
    }

    @Test
    void knownSizeIsStreamedWithDeclaredContentLength() {
        var metadataRelay = new AttachmentRelayService(
                new com.discord.gateway.relay.AttachmentDownloader() {
                    @Override
                    public java.io.InputStream download(String url) {
                        return new ByteArrayInputStream("bytes".getBytes());
                    }

                    @Override
                    public DownloadedAttachment downloadWithMetadata(String url) {
                        return new DownloadedAttachment(new ByteArrayInputStream("bytes".getBytes()), 5L);
                    }
                },
                s3Client, CircuitBreaker.ofDefaults("garage-meta"), guildConfigRepository,
                new SimpleMeterRegistry(), DEFAULT_MAX, "discord-attachments", "http://192.168.10.96");

        metadataRelay.relay("https://cdn.discordapp.com/a.txt", "a.txt", 5L, "guild-1", "msg-7", 0L);

        ArgumentCaptor<PutObjectRequest> request = ArgumentCaptor.forClass(PutObjectRequest.class);
        ArgumentCaptor<RequestBody> body = ArgumentCaptor.forClass(RequestBody.class);
        verify(s3Client).putObject(request.capture(), body.capture());
        assertThat(request.getValue().key()).isEqualTo("guild-1/msg-7/a.txt");
        assertThat(request.getValue().contentLength()).isEqualTo(5L);
        assertThat(body.getValue().optionalContentLength()).contains(5L);
    }

    @Test
    void cdnOptimizedSmallerContentLengthSucceedsDespiteLargerGatewaySize() {
        byte[] cdnOptimizedPng = new byte[7156];
        var cdnRelay = new AttachmentRelayService(
                new com.discord.gateway.relay.AttachmentDownloader() {
                    @Override
                    public java.io.InputStream download(String url) {
                        return new ByteArrayInputStream(cdnOptimizedPng);
                    }

                    @Override
                    public DownloadedAttachment downloadWithMetadata(String url) {
                        return new DownloadedAttachment(new ByteArrayInputStream(cdnOptimizedPng), 7156L);
                    }
                },
                s3Client, CircuitBreaker.ofDefaults("garage-cdn"), guildConfigRepository,
                new SimpleMeterRegistry(), DEFAULT_MAX, "discord-attachments", "http://192.168.10.96");

        when(s3Client.putObject(any(PutObjectRequest.class), any(RequestBody.class)))
                .thenAnswer(inv -> {
                    RequestBody body = inv.getArgument(1);
                    byte[] read = body.contentStreamProvider().newStream().readAllBytes();
                    assertThat(read).hasSize(7156);
                    return null;
                });

        String result = cdnRelay.relay("https://cdn.discordapp.com/image.png", "image.png", 8234L, "guild-1", "msg-cdn", 0L);
        assertThat(result).isEqualTo("http://192.168.10.96/discord-attachments/guild-1/msg-cdn/image.png");

        ArgumentCaptor<PutObjectRequest> request = ArgumentCaptor.forClass(PutObjectRequest.class);
        verify(s3Client).putObject(request.capture(), any(RequestBody.class));
        assertThat(request.getValue().contentLength()).isEqualTo(7156L);
    }

    @Test
    void unknownSizeFallsBackToBufferedUpload() {
        relayService.relay("https://cdn.discordapp.com/b.txt", "b.txt", 0L, "guild-1", "msg-8", 0L);

        ArgumentCaptor<PutObjectRequest> request = ArgumentCaptor.forClass(PutObjectRequest.class);
        verify(s3Client).putObject(request.capture(), any(RequestBody.class));
        assertThat(request.getValue().contentLength()).isEqualTo(5L);
    }

    @Test
    void multipleAttachmentsAreRelayedConcurrentlyInOrder() {
        var started = new java.util.concurrent.CountDownLatch(3);
        var parallel = new AttachmentRelayService(
                url -> {
                    started.countDown();
                    try {
                        if (!started.await(5, java.util.concurrent.TimeUnit.SECONDS)) {
                            throw new java.io.IOException("downloads did not run concurrently");
                        }
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                    }
                    return new ByteArrayInputStream("bytes".getBytes());
                },
                s3Client, CircuitBreaker.ofDefaults("garage-parallel"), guildConfigRepository,
                new SimpleMeterRegistry(), DEFAULT_MAX, "discord-attachments", "http://garage");

        var urls = parallel.relayAll(java.util.List.of(
                new AttachmentRelayService.Source("https://cdn.discordapp.com/1", "a.png", 5),
                new AttachmentRelayService.Source("https://cdn.discordapp.com/2", "b.png", 5),
                new AttachmentRelayService.Source("https://cdn.discordapp.com/3", "c.png", 5)),
                "guild-1", "msg-9", 0L);

        assertThat(started.getCount()).isZero();
        assertThat(urls).containsExactly(
                "http://garage/discord-attachments/guild-1/msg-9/a.png",
                "http://garage/discord-attachments/guild-1/msg-9/b.png",
                "http://garage/discord-attachments/guild-1/msg-9/c.png");
        parallel.close();
    }

    @Test
    void oneOversizedAttachmentFailsTheWholeBatch() {
        assertThatThrownBy(() -> relayService.relayAll(java.util.List.of(
                        new AttachmentRelayService.Source("https://cdn.discordapp.com/1", "ok.png", 5),
                        new AttachmentRelayService.Source("https://cdn.discordapp.com/2", "huge.bin", DEFAULT_MAX + 1)),
                "guild-1", "msg-10", 0L))
                .isInstanceOf(AttachmentRelayException.class)
                .hasMessageContaining("exceeds");
    }

    @Test
    void unmeasuredStreamExceedingLimitIsRejected() {
        // Stream of 200 bytes with sizeBytes = 0 and max 100 bytes
        var customRelay = new AttachmentRelayService(
                url -> new ByteArrayInputStream(new byte[200]),
                s3Client,
                CircuitBreaker.ofDefaults("garage-test"),
                guildConfigRepository,
                new SimpleMeterRegistry(),
                100L,
                "discord-attachments",
                "http://garage");

        assertThatThrownBy(() ->
                customRelay.relay("http://cdn.discord.com/stream.bin", "stream.bin", 0L, "guild-1", "msg-11", 100L))
                .isInstanceOf(AttachmentRelayException.class)
                .hasMessageContaining("exceeded limit");
    }

    @Test
    void pathTraversalInFilenameIsSanitized() {
        var captor = ArgumentCaptor.forClass(PutObjectRequest.class);
        relayService.relay("http://cdn.discord.com/file.txt", "../../etc/passwd", 5L, "guild-1", "msg-12", 0L);
        verify(s3Client).putObject(captor.capture(), any(RequestBody.class));
        assertThat(captor.getValue().key()).isEqualTo("guild-1/msg-12/passwd");
    }

    @Test
    void truncatedStreamThrowsAndFailsRelay() {
        var customRelay = new AttachmentRelayService(
                new com.discord.gateway.relay.AttachmentDownloader() {
                    @Override
                    public java.io.InputStream download(String url) {
                        return new ByteArrayInputStream("bytes".getBytes());
                    }

                    @Override
                    public DownloadedAttachment downloadWithMetadata(String url) {
                        return new DownloadedAttachment(new ByteArrayInputStream("bytes".getBytes()), 10L);
                    }
                },
                s3Client,
                CircuitBreaker.ofDefaults("garage-test"),
                guildConfigRepository,
                new SimpleMeterRegistry(),
                DEFAULT_MAX,
                "discord-attachments",
                "http://192.168.10.96");

        when(s3Client.putObject(any(PutObjectRequest.class), any(RequestBody.class)))
                .thenAnswer(inv -> {
                    RequestBody body = inv.getArgument(1);
                    body.contentStreamProvider().newStream().readAllBytes();
                    return null;
                });

        assertThatThrownBy(() ->
                customRelay.relay("http://cdn.discord.com/file.txt", "file.txt", 10L, "guild-1", "msg-trunc", 0L))
                .isInstanceOf(AttachmentRelayException.class)
                .hasMessageContaining("Failed to relay attachment");
    }
}
