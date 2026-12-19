package com.discord.gateway.model;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

import java.util.List;
import java.util.Map;
import java.util.Set;

@JsonIgnoreProperties(ignoreUnknown = true)
public record OutboundResponsePayload(
        String responseType,
        String interactionToken,
        String messageId,
        String channelId,
        String content,
        List<Map<String, Object>> embeds,
        List<OutboundAttachment> attachments,
        Boolean finished,
        String correlationId,
        List<Map<String, Object>> components,
        Boolean componentsV2
) {
    private static final Set<Integer> V2_ONLY_TYPES = Set.of(9, 10, 11, 12, 13, 14, 17);

    public OutboundResponsePayload(
            String responseType,
            String interactionToken,
            String messageId,
            String channelId,
            String content,
            List<Map<String, Object>> embeds,
            List<OutboundAttachment> attachments,
            Boolean finished,
            String correlationId,
            List<Map<String, Object>> components
    ) {
        this(responseType, interactionToken, messageId, channelId, content, embeds, attachments, finished, correlationId, components, null);
    }

    public OutboundResponsePayload(
            String responseType,
            String interactionToken,
            String messageId,
            String channelId,
            String content,
            List<Map<String, Object>> embeds,
            List<OutboundAttachment> attachments,
            Boolean finished,
            String correlationId
    ) {
        this(responseType, interactionToken, messageId, channelId, content, embeds, attachments, finished, correlationId, null, null);
    }

    public boolean hasContent() {
        return (content != null && !content.isBlank())
                || (embeds != null && !embeds.isEmpty())
                || (attachments != null && !attachments.isEmpty())
                || (components != null && !components.isEmpty());
    }

    public boolean hasComponents() {
        return components != null && !components.isEmpty();
    }

    public boolean usesComponentsV2() {
        if (componentsV2 != null) {
            return componentsV2 && hasComponents();
        }
        if (!hasComponents()) {
            return false;
        }
        for (var component : components) {
            if (component != null && component.get("type") instanceof Number n && V2_ONLY_TYPES.contains(n.intValue())) {
                return true;
            }
        }
        return false;
    }

    public boolean isDeferred() {
        return "DEFERRED_REPLY".equals(responseType) || "DEFERRED_UPDATE".equals(responseType);
    }

    public OutboundResponsePayload withMaskedToken() {
        if (interactionToken == null || interactionToken.isBlank()) {
            return this;
        }
        return new OutboundResponsePayload(
                responseType, "[REDACTED]", messageId, channelId, content,
                embeds, attachments, finished, correlationId, components, componentsV2);
    }
}
