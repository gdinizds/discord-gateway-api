package com.discord.gateway.unit;

import com.discord.gateway.executor.BotMessageRegistry;
import com.discord.gateway.executor.DiscordResponseExecutor;
import com.discord.gateway.executor.InteractionHookRegistry;
import com.discord.gateway.model.OutboundResponsePayload;
import com.discord.gateway.relay.AttachmentDownloader;
import net.dv8tion.jda.api.JDA;
import net.dv8tion.jda.api.components.Component;
import net.dv8tion.jda.api.components.MessageTopLevelComponent;
import net.dv8tion.jda.api.components.container.Container;
import net.dv8tion.jda.api.entities.Message;
import net.dv8tion.jda.api.entities.channel.concrete.ThreadChannel;
import net.dv8tion.jda.api.entities.channel.middleman.GuildMessageChannel;
import net.dv8tion.jda.api.interactions.InteractionHook;
import net.dv8tion.jda.api.requests.restaction.MessageCreateAction;
import net.dv8tion.jda.api.requests.restaction.WebhookMessageCreateAction;
import net.dv8tion.jda.api.requests.restaction.WebhookMessageEditAction;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.Duration;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.RETURNS_SELF;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class DiscordResponseExecutorTest {

    @Mock
    private InteractionHookRegistry hookRegistry;

    @Mock
    private InteractionHook hook;

    @Mock
    private AttachmentDownloader attachmentDownloader;

    @Mock
    private JDA jda;

    @Mock
    private BotMessageRegistry botMessageRegistry;

    private DiscordResponseExecutor executor;

    @BeforeEach
    void setUp() {
        executor = new DiscordResponseExecutor(hookRegistry, botMessageRegistry, attachmentDownloader, jda);
        lenient().when(hookRegistry.getHook(anyString())).thenReturn(Optional.of(hook));
    }

    @Test
    @SuppressWarnings("unchecked")
    void replyCallsSendMessage() {
        var msgAction = mock(WebhookMessageCreateAction.class);
        when(hook.sendMessage(anyString())).thenReturn(msgAction);
        var sent = message("sent-1", "chan-1");
        when(msgAction.submit()).thenReturn(CompletableFuture.completedFuture(sent));

        var payload = new OutboundResponsePayload(
                "REPLY", "token123", null, null, "Hello!", null, null, null, null);
        var result = executor.execute(payload);

        verify(hook).sendMessage("Hello!");
        assertThat(result.success()).isTrue();
        assertThat(result.discordMessageId()).isEqualTo("sent-1");
        assertThat(result.discordChannelId()).isEqualTo("chan-1");
    }

    @Test
    @SuppressWarnings("unchecked")
    void replyWithComponentsSetsActionRows() {
        var msgAction = mock(WebhookMessageCreateAction.class);
        when(hook.sendMessage(anyString())).thenReturn(msgAction);
        var sent = message("sent-2", "chan-1");
        when(msgAction.submit()).thenReturn(CompletableFuture.completedFuture(sent));

        var componentMap = java.util.Map.<String, Object>of(
                "type", 1,
                "components", java.util.List.of(
                        java.util.Map.of("type", 2, "custom_id", "btn_prev", "label", "Anterior", "style", "PRIMARY"),
                        java.util.Map.of("type", 2, "custom_id", "btn_next", "label", "Próximo", "style", "PRIMARY")
                )
        );

        var payload = new OutboundResponsePayload(
                "REPLY", "token123", null, null, "Resultados", null, null, null, "corr-1",
                java.util.List.of(componentMap));
        var result = executor.execute(payload);

        verify(hook).sendMessage("Resultados");
        verify(msgAction).setComponents(any(java.util.Collection.class));
        assertThat(result.success()).isTrue();
    }

    @Test
    @SuppressWarnings("unchecked")
    void ephemeralReplyCallsSendMessageWithEphemeralFlag() {
        var msgAction = mock(WebhookMessageCreateAction.class);
        when(hook.sendMessage(anyString())).thenReturn(msgAction);
        when(msgAction.setEphemeral(anyBoolean())).thenReturn(msgAction);

        var payload = new OutboundResponsePayload(
                "EPHEMERAL_REPLY", "token123", null, null, "Only you!", null, null, null, null);
        executor.execute(payload);

        verify(hook).sendMessage("Only you!");
        verify(msgAction).setEphemeral(true);
    }

    @Test
    @SuppressWarnings("unchecked")
    void updateMessageCallsEditOriginal() {
        var editAction = mock(WebhookMessageEditAction.class);
        when(hook.editOriginal(anyString())).thenReturn(editAction);

        var payload = new OutboundResponsePayload(
                "UPDATE_MESSAGE", "token123", "msg123", null, "Edited!", null, null, null, null);
        executor.execute(payload);

        verify(hook).editOriginal("Edited!");
    }

    @Test
    @SuppressWarnings("unchecked")
    void deferredReplyEditsOriginal() {
        // DEFERRED_REPLY edits the loading message created by deferReply()
        var editAction = mock(WebhookMessageEditAction.class);
        when(hook.editOriginal(anyString())).thenReturn(editAction);

        var payload = new OutboundResponsePayload(
                "DEFERRED_REPLY", "token123", null, null, "Processing done!", null, null, null, null);
        executor.execute(payload);

        verify(hook).editOriginal("Processing done!");
    }

    @Test
    @SuppressWarnings("unchecked")
    void deferredUpdateCallsEditOriginal() {
        var editAction = mock(WebhookMessageEditAction.class);
        when(hook.editOriginal(anyString())).thenReturn(editAction);

        var payload = new OutboundResponsePayload(
                "DEFERRED_UPDATE", "token123", "msg123", null, "Updated!", null, null, null, null);
        executor.execute(payload);

        verify(hook).editOriginal("Updated!");
    }

    @Test
    void hookNotFoundReturnsFailureResult() {
        when(hookRegistry.getHook(anyString())).thenReturn(Optional.empty());

        var payload = new OutboundResponsePayload(
                "REPLY", "missing-token", null, null, "Hello!", null, null, null, null);
        var result = executor.execute(payload);

        assertThat(result.success()).isFalse();
        assertThat(result.discordError()).contains("hook");
    }

    @Test
    @SuppressWarnings("unchecked")
    void channelReplyWorksInThreads() {
        var thread = mock(ThreadChannel.class);
        var createAction = mock(MessageCreateAction.class, RETURNS_SELF);
        when(jda.getChannelById(GuildMessageChannel.class, "thread-1")).thenReturn(thread);
        when(thread.sendMessage(anyString())).thenReturn(createAction);
        var sent = message("bot-1", "thread-1");
        doReturn(CompletableFuture.completedFuture(sent)).when(createAction).submit();

        var payload = new OutboundResponsePayload(
                "REPLY", null, "origin-1", "thread-1", "Oi", null, null, null, null);
        var result = executor.execute(payload);

        assertThat(result.success()).isTrue();
        verify(thread).sendMessage("Oi");
        verify(createAction).setMessageReference("origin-1");
        verify(botMessageRegistry).register("origin-1", "bot-1");
    }

    @Test
    @SuppressWarnings("unchecked")
    void discordRejectionReturnsFailureAndSendsFallback() {
        var msgAction = mock(WebhookMessageCreateAction.class);
        var fallback = mock(WebhookMessageCreateAction.class);
        when(hook.sendMessage("Hello!")).thenReturn(msgAction);
        when(hook.sendMessage("Ocorreu uma falha ao enviar a resposta.")).thenReturn(fallback);
        when(fallback.setEphemeral(true)).thenReturn(fallback);
        when(msgAction.submit()).thenReturn(CompletableFuture.failedFuture(new IllegalStateException("Unknown Webhook")));

        var result = executor.execute(new OutboundResponsePayload(
                "REPLY", "token123", null, null, "Hello!", null, null, null, null));

        assertThat(result.success()).isFalse();
        assertThat(result.discordError()).contains("Unknown Webhook");
        verify(fallback).queue(isNull(), any());
    }

    @Test
    @SuppressWarnings("unchecked")
    void slowDiscordReturnsTimeoutFailure() {
        var slowExecutor = new DiscordResponseExecutor(hookRegistry, botMessageRegistry, attachmentDownloader, jda,
                Duration.ofMillis(50));
        var msgAction = mock(WebhookMessageCreateAction.class);
        when(hook.sendMessage(anyString())).thenReturn(msgAction);
        when(msgAction.submit()).thenReturn(new CompletableFuture<>());

        var result = slowExecutor.execute(new OutboundResponsePayload(
                "REPLY", "token123", null, null, "Hello!", null, null, null, null));

        assertThat(result.success()).isFalse();
        assertThat(result.discordError()).contains("timeout");
    }

    @Test
    @SuppressWarnings("unchecked")
    void replyWithComponentsV2SendsComponentTreeWithFlag() {
        var msgAction = mock(WebhookMessageCreateAction.class);
        when(hook.sendMessageComponents(any(Collection.class))).thenReturn(msgAction);
        var sent = message("sent-v2", "chan-1");
        when(msgAction.submit()).thenReturn(CompletableFuture.completedFuture(sent));

        var payload = new OutboundResponsePayload(
                "REPLY", "token123", null, null, null, null, null, true, "corr-v2",
                List.of(v2Container()), true);
        var result = executor.execute(payload);

        ArgumentCaptor<Collection<? extends MessageTopLevelComponent>> captor = ArgumentCaptor.forClass(Collection.class);
        verify(hook).sendMessageComponents(captor.capture());
        verify(msgAction).useComponentsV2(true);
        verify(hook, never()).sendMessage(anyString());
        assertThat(result.success()).isTrue();

        var components = List.copyOf(captor.getValue());
        assertThat(components).hasSize(1);
        assertThat(components.getFirst().getType()).isEqualTo(Component.Type.CONTAINER);
        var container = (Container) components.getFirst();
        assertThat(container.getAccentColorRaw()).isEqualTo(0x3B82F6);
        assertThat(container.getComponents()).extracting(Component::getType).containsExactly(
                Component.Type.TEXT_DISPLAY, Component.Type.SEPARATOR, Component.Type.ACTION_ROW);
    }

    @Test
    @SuppressWarnings("unchecked")
    void updateWithComponentsV2ReplacesOriginal() {
        var editAction = mock(WebhookMessageEditAction.class);
        when(hook.editOriginalComponents(any(Collection.class))).thenReturn(editAction);
        var edited = message("msg123", "chan-1");
        when(editAction.submit()).thenReturn(CompletableFuture.completedFuture(edited));

        var payload = new OutboundResponsePayload(
                "UPDATE_MESSAGE", "token123", "msg123", null, null, null, null, true, "corr-v2",
                List.of(v2Container()), null);
        var result = executor.execute(payload);

        verify(hook).editOriginalComponents(any(Collection.class));
        verify(editAction).useComponentsV2(true);
        verify(editAction).setReplace(true);
        verify(hook, never()).editOriginal(anyString());
        assertThat(result.success()).isTrue();
    }

    @Test
    @SuppressWarnings("unchecked")
    void channelReplyWithComponentsV2UsesSendMessageComponents() {
        var channel = mock(GuildMessageChannel.class);
        var createAction = mock(MessageCreateAction.class, RETURNS_SELF);
        when(jda.getChannelById(GuildMessageChannel.class, "chan-1")).thenReturn(channel);
        when(channel.sendMessageComponents(any(Collection.class))).thenReturn(createAction);
        doReturn(CompletableFuture.completedFuture(message("bot-2", "chan-1"))).when(createAction).submit();

        var payload = new OutboundResponsePayload(
                "REPLY", null, "origin-2", "chan-1", null, null, null, true, "corr-v2",
                List.of(v2Container()), true);
        var result = executor.execute(payload);

        assertThat(result.success()).isTrue();
        verify(channel, never()).sendMessage(anyString());
        verify(createAction).useComponentsV2(true);
        verify(createAction).setMessageReference("origin-2");
        verify(botMessageRegistry).register("origin-2", "bot-2");
    }

    private static Map<String, Object> v2Container() {
        return Map.of(
                "type", 17,
                "accent_color", 0x3B82F6,
                "components", List.of(
                        Map.of("type", 10, "content", "## Clima em São Paulo"),
                        Map.of("type", 14, "divider", true, "spacing", 1),
                        Map.of("type", 1, "components", List.of(
                                Map.of("type", 2, "style", "SECONDARY", "custom_id", "weather:prev:s1",
                                        "label", "◀ Anterior", "disabled", true),
                                Map.of("type", 2, "style", 1, "custom_id", "weather:next:s1",
                                        "label", "Próximo ▶")))));
    }

    private static Message message(String id, String channelId) {
        var message = mock(Message.class);
        lenient().when(message.getId()).thenReturn(id);
        lenient().when(message.getChannelId()).thenReturn(channelId);
        return message;
    }
}
