package com.discord.gateway.executor;

import com.discord.gateway.model.DispatchResult;
import com.discord.gateway.model.OutboundAttachment;
import com.discord.gateway.model.OutboundResponsePayload;
import com.discord.gateway.relay.AttachmentDownloader;
import net.dv8tion.jda.api.EmbedBuilder;
import net.dv8tion.jda.api.JDA;
import net.dv8tion.jda.api.components.MessageTopLevelComponent;
import net.dv8tion.jda.api.components.actionrow.ActionRow;
import net.dv8tion.jda.api.components.actionrow.ActionRowChildComponent;
import net.dv8tion.jda.api.components.buttons.Button;
import net.dv8tion.jda.api.components.buttons.ButtonStyle;
import net.dv8tion.jda.api.components.utils.ComponentDeserializer;
import net.dv8tion.jda.api.entities.Message;
import net.dv8tion.jda.api.entities.MessageEmbed;
import net.dv8tion.jda.api.entities.channel.middleman.GuildMessageChannel;
import net.dv8tion.jda.api.interactions.InteractionHook;
import net.dv8tion.jda.api.requests.RestAction;
import net.dv8tion.jda.api.requests.restaction.MessageCreateAction;
import net.dv8tion.jda.api.utils.FileUpload;
import net.dv8tion.jda.api.utils.data.DataObject;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

@Component
public class DiscordResponseExecutor {

    private static final Logger log = LoggerFactory.getLogger(DiscordResponseExecutor.class);
    static final Duration DEFAULT_TIMEOUT = Duration.ofSeconds(30);

    private final InteractionHookRegistry hookRegistry;
    private final BotMessageRegistry botMessageRegistry;
    private final AttachmentDownloader attachmentDownloader;
    private final JDA jda;
    private final Duration timeout;

    @Autowired
    public DiscordResponseExecutor(InteractionHookRegistry hookRegistry,
                                   BotMessageRegistry botMessageRegistry,
                                   AttachmentDownloader attachmentDownloader,
                                   JDA jda) {
        this(hookRegistry, botMessageRegistry, attachmentDownloader, jda, DEFAULT_TIMEOUT);
    }

    public DiscordResponseExecutor(InteractionHookRegistry hookRegistry,
                                   BotMessageRegistry botMessageRegistry,
                                   AttachmentDownloader attachmentDownloader,
                                   JDA jda,
                                   Duration timeout) {
        this.hookRegistry = hookRegistry;
        this.botMessageRegistry = botMessageRegistry;
        this.attachmentDownloader = attachmentDownloader;
        this.jda = jda;
        this.timeout = timeout;
    }

    public DispatchResult execute(OutboundResponsePayload payload) {
        boolean hasToken = payload.interactionToken() != null && !payload.interactionToken().isBlank();
        try {
            return hasToken ? executeViaHook(payload) : executeViaChannel(payload);
        } catch (Exception e) {
            log.error("Discord dispatch failed [responseType={}]", payload.responseType(), e);
            return DispatchResult.failure(e.getMessage());
        }
    }

    private DispatchResult executeViaHook(OutboundResponsePayload payload) {
        var hookOpt = hookRegistry.getHook(payload.interactionToken());
        if (hookOpt.isEmpty()) {
            if (payload.channelId() != null && payload.messageId() != null) {
                return executeViaChannel(payload);
            }
            log.warn("No hook registered for interactionToken [responseType={}]", payload.responseType());
            return DispatchResult.failure("no hook found for the provided interactionToken");
        }
        InteractionHook hook = hookOpt.get();
        if (Boolean.TRUE.equals(payload.finished()) || "UPDATE_MESSAGE".equals(payload.responseType())) {
            hookRegistry.remove(payload.interactionToken());
        }
        return switch (payload.responseType()) {
            case "REPLY"           -> sendViaHook(hook, payload, false);
            case "EPHEMERAL_REPLY" -> sendViaHook(hook, payload, true);
            case "DEFERRED_REPLY",
                 "UPDATE_MESSAGE",
                 "DEFERRED_UPDATE" -> editViaHook(hook, payload);
            default -> DispatchResult.failure("unmapped responseType: " + payload.responseType());
        };
    }

    private DispatchResult sendViaHook(InteractionHook hook, OutboundResponsePayload payload, boolean ephemeral) {
        if (payload.usesComponentsV2()) {
            var files = openFiles(payload.attachments());
            var action = hook.sendMessageComponents(buildComponentsV2(payload.components(), files));
            action.useComponentsV2(true);
            if (ephemeral) action.setEphemeral(true);
            if (!files.isEmpty()) action.addFiles(files);
            return await(action, () -> hook.sendMessage("Ocorreu uma falha ao enviar a resposta.")
                    .setEphemeral(true).queue(null, e -> log.warn("Failed to send hook error fallback", e)));
        }

        var action = hook.sendMessage(text(payload));
        if (ephemeral) action.setEphemeral(true);

        var embeds = buildEmbeds(payload.embeds());
        if (!embeds.isEmpty()) action.addEmbeds(embeds);

        var files = openFiles(payload.attachments());
        if (!files.isEmpty()) action.addFiles(files);

        var components = buildComponents(payload.components());
        if (!components.isEmpty()) action.setComponents(components);

        return await(action, () -> hook.sendMessage("Ocorreu uma falha ao enviar a resposta.")
                .setEphemeral(true).queue(null, e -> log.warn("Failed to send hook error fallback", e)));
    }

    private DispatchResult editViaHook(InteractionHook hook, OutboundResponsePayload payload) {
        if (payload.usesComponentsV2()) {
            var files = openFiles(payload.attachments());
            var action = hook.editOriginalComponents(buildComponentsV2(payload.components(), files));
            action.useComponentsV2(true);
            action.setReplace(true);
            if (!files.isEmpty()) action.setFiles(files);
            return await(action, () -> hook.sendMessage("Ocorreu uma falha ao editar a resposta.")
                    .setEphemeral(true).queue(null, e -> log.warn("Failed to send hook error fallback", e)));
        }

        var action = hook.editOriginal(text(payload));

        var embeds = buildEmbeds(payload.embeds());
        if (!embeds.isEmpty()) action.setEmbeds(embeds);

        var files = openFiles(payload.attachments());
        if (!files.isEmpty()) action.setFiles(files);

        var components = buildComponents(payload.components());
        if (!components.isEmpty()) action.setComponents(components);

        return await(action, () -> hook.sendMessage("Ocorreu uma falha ao editar a resposta.")
                .setEphemeral(true).queue(null, e -> log.warn("Failed to send hook error fallback", e)));
    }

    private DispatchResult executeViaChannel(OutboundResponsePayload payload) {
        var channel = jda.getChannelById(GuildMessageChannel.class, payload.channelId());
        if (channel == null) {
            log.warn("Channel not found [channelId={}]", payload.channelId());
            return DispatchResult.failure("channel not found: " + payload.channelId());
        }
        return switch (payload.responseType()) {
            case "REPLY"          -> sendViaChannel(channel, payload);
            case "UPDATE_MESSAGE" -> editViaChannel(channel, payload);
            default -> DispatchResult.failure("responseType " + payload.responseType() + " not supported for channel dispatch");
        };
    }

    private DispatchResult sendViaChannel(GuildMessageChannel channel, OutboundResponsePayload payload) {
        MessageCreateAction action;
        if (payload.usesComponentsV2()) {
            var files = openFiles(payload.attachments());
            action = channel.sendMessageComponents(buildComponentsV2(payload.components(), files));
            action.useComponentsV2(true);
            if (!files.isEmpty()) action.addFiles(files);
        } else {
            action = channel.sendMessage(text(payload));

            var embeds = buildEmbeds(payload.embeds());
            if (!embeds.isEmpty()) action.addEmbeds(embeds);

            var files = openFiles(payload.attachments());
            if (!files.isEmpty()) action.addFiles(files);

            var components = buildComponents(payload.components());
            if (!components.isEmpty()) action.setComponents(components);
        }
        if (payload.messageId() != null) {
            action.setMessageReference(payload.messageId()).failOnInvalidReply(false);
        }

        var result = await(action, () -> {
            var fallback = channel.sendMessage("Ocorreu uma falha ao enviar a resposta.");
            if (payload.messageId() != null) fallback.setMessageReference(payload.messageId()).failOnInvalidReply(false);
            fallback.queue(null, e -> log.warn("Failed to send channel error fallback", e));
        });
        if (result.success() && payload.messageId() != null && result.discordMessageId() != null) {
            botMessageRegistry.register(payload.messageId(), result.discordMessageId());
        }
        return result;
    }

    private DispatchResult editViaChannel(GuildMessageChannel channel, OutboundResponsePayload payload) {
        String targetId = botMessageRegistry.getBotMessageId(payload.messageId()).orElse(payload.messageId());
        if (payload.usesComponentsV2()) {
            var files = openFiles(payload.attachments());
            var action = channel.editMessageComponentsById(targetId, buildComponentsV2(payload.components(), files));
            action.useComponentsV2(true);
            action.setReplace(true);
            if (!files.isEmpty()) action.setFiles(files);
            return await(action, () -> channel.sendMessage("Ocorreu uma falha ao editar a resposta.")
                    .queue(null, e -> log.warn("Failed to send channel error fallback", e)));
        }

        var action = channel.editMessageById(targetId, text(payload));

        var embeds = buildEmbeds(payload.embeds());
        if (!embeds.isEmpty()) action.setEmbeds(embeds);

        var files = openFiles(payload.attachments());
        if (!files.isEmpty()) action.setFiles(files);

        var components = buildComponents(payload.components());
        if (!components.isEmpty()) action.setComponents(components);

        return await(action, () -> channel.sendMessage("Ocorreu uma falha ao editar a resposta.")
                .queue(null, e -> log.warn("Failed to send channel error fallback", e)));
    }

    private DispatchResult await(RestAction<Message> action, Runnable onFailure) {
        try {
            Message message = action.submit().get(timeout.toMillis(), TimeUnit.MILLISECONDS);
            return message == null
                    ? DispatchResult.success(null, null)
                    : DispatchResult.success(message.getId(), message.getChannelId());
        } catch (ExecutionException e) {
            Throwable cause = e.getCause() != null ? e.getCause() : e;
            log.error("Discord rejected the response", cause);
            onFailure.run();
            return DispatchResult.failure(cause.getMessage());
        } catch (TimeoutException e) {
            log.error("Discord did not answer within {}", timeout);
            return DispatchResult.failure("timeout after " + timeout);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return DispatchResult.failure("interrupted");
        }
    }

    private static String text(OutboundResponsePayload payload) {
        return payload.content() != null ? payload.content() : "";
    }

    private List<MessageEmbed> buildEmbeds(List<Map<String, Object>> embedMaps) {
        if (embedMaps == null || embedMaps.isEmpty()) return List.of();
        List<MessageEmbed> embeds = new ArrayList<>();
        for (var map : embedMaps) {
            var eb = new EmbedBuilder();
            if (map.get("title")       instanceof String s) eb.setTitle(s);
            if (map.get("description") instanceof String s) eb.setDescription(s);
            if (map.get("url")         instanceof String s) eb.setUrl(s);
            if (map.get("color")       instanceof Number n) eb.setColor(n.intValue());
            if (map.get("footer")      instanceof Map<?, ?> f) {
                eb.setFooter(
                        f.get("text")     instanceof String s ? s : null,
                        f.get("icon_url") instanceof String s ? s : null);
            }
            if (map.get("image")     instanceof Map<?, ?> img && img.get("url") instanceof String s) eb.setImage(s);
            if (map.get("thumbnail") instanceof Map<?, ?> th  && th.get("url")  instanceof String s) eb.setThumbnail(s);
            if (map.get("author")    instanceof Map<?, ?> a) {
                eb.setAuthor(
                        a.get("name")     instanceof String s ? s : null,
                        a.get("url")      instanceof String s ? s : null,
                        a.get("icon_url") instanceof String s ? s : null);
            }
            if (map.get("fields") instanceof List<?> fields) {
                for (var f : fields) {
                    if (f instanceof Map<?, ?> field) {
                        eb.addField(
                                field.get("name")   instanceof String s ? s : "",
                                field.get("value")  instanceof String s ? s : "",
                                Boolean.TRUE.equals(field.get("inline")));
                    }
                }
            }
            embeds.add(eb.build());
        }
        return embeds;
    }

    private List<FileUpload> openFiles(List<OutboundAttachment> attachments) {
        if (attachments == null || attachments.isEmpty()) return List.of();
        List<FileUpload> files = new ArrayList<>();
        for (var att : attachments) {
            try {
                var upload = FileUpload.fromData(attachmentDownloader.download(att.url()), att.name());
                if (att.description() != null) upload.setDescription(att.description());
                files.add(upload);
            } catch (Exception e) {
                log.error("Failed to open attachment [url={}, name={}]", att.url(), att.name(), e);
            }
        }
        return files;
    }

    private List<MessageTopLevelComponent> buildComponentsV2(List<Map<String, Object>> componentMaps,
                                                             List<FileUpload> files) {
        List<DataObject> data = new ArrayList<>(componentMaps.size());
        for (var map : componentMaps) {
            var object = DataObject.empty();
            for (var entry : map.entrySet()) {
                object.put(entry.getKey(), deepCopy(entry.getValue()));
            }
            data.add(object);
        }
        return new ComponentDeserializer(files)
                .deserializeAs(MessageTopLevelComponent.class, data)
                .toList();
    }

    private static Object deepCopy(Object value) {
        if (value instanceof Map<?, ?> map) {
            Map<String, Object> copy = new LinkedHashMap<>();
            map.forEach((k, v) -> copy.put(String.valueOf(k), deepCopy(v)));
            if (copy.get("type") instanceof Number type && type.intValue() == 2
                    && copy.get("style") instanceof String style) {
                copy.put("style", buttonStyle(style).getKey());
            }
            return copy;
        }
        if (value instanceof List<?> list) {
            List<Object> copy = new ArrayList<>(list.size());
            list.forEach(v -> copy.add(deepCopy(v)));
            return copy;
        }
        return value;
    }

    private List<ActionRow> buildComponents(List<Map<String, Object>> componentMaps) {
        if (componentMaps == null || componentMaps.isEmpty()) return List.of();
        List<ActionRow> rows = new ArrayList<>();
        for (var rowMap : componentMaps) {
            if (rowMap.get("components") instanceof List<?> items) {
                List<ActionRowChildComponent> buttons = new ArrayList<>();
                for (var item : items) {
                    if (item instanceof Map<?, ?> btn) {
                        String id = btn.get("custom_id") instanceof String s ? s : (btn.get("id") instanceof String s2 ? s2 : null);
                        String label = btn.get("label") instanceof String s ? s : "";
                        String url = btn.get("url") instanceof String s ? s : null;
                        boolean disabled = Boolean.TRUE.equals(btn.get("disabled"));
                        Object styleObj = btn.get("style");

                        Button button;
                        if (url != null && !url.isBlank()) {
                            button = Button.link(url, label.isBlank() ? "Link" : label);
                        } else {
                            ButtonStyle bs = ButtonStyle.PRIMARY;
                            if (styleObj instanceof Number n) {
                                bs = buttonStyle(n.intValue());
                            } else if (styleObj instanceof String s) {
                                bs = buttonStyle(s);
                            }
                            button = Button.of(bs, id != null ? id : "btn", label);
                        }
                        if (disabled) {
                            button = button.asDisabled();
                        }
                        buttons.add(button);
                    }
                }
                if (!buttons.isEmpty()) {
                    rows.add(ActionRow.of(buttons));
                }
            }
        }
        return rows;
    }

    private static ButtonStyle buttonStyle(int key) {
        return switch (key) {
            case 2 -> ButtonStyle.SECONDARY;
            case 3 -> ButtonStyle.SUCCESS;
            case 4 -> ButtonStyle.DANGER;
            case 5 -> ButtonStyle.LINK;
            default -> ButtonStyle.PRIMARY;
        };
    }

    private static ButtonStyle buttonStyle(String name) {
        return switch (name.toUpperCase()) {
            case "SECONDARY" -> ButtonStyle.SECONDARY;
            case "SUCCESS" -> ButtonStyle.SUCCESS;
            case "DANGER" -> ButtonStyle.DANGER;
            case "LINK" -> ButtonStyle.LINK;
            default -> ButtonStyle.PRIMARY;
        };
    }
}
