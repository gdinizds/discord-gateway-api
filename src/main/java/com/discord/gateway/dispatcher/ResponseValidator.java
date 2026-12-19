package com.discord.gateway.dispatcher;

import com.discord.gateway.model.OutboundResponsePayload;
import com.discord.gateway.model.PayloadValidationException;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.Set;

@Component
public class ResponseValidator {

    private static final Set<String> VALID_TYPES = Set.of(
            "REPLY", "EPHEMERAL_REPLY", "UPDATE_MESSAGE", "DEFERRED_REPLY", "DEFERRED_UPDATE");

    private static final Set<String> CONTENT_REQUIRED_TYPES = Set.of(
            "REPLY", "EPHEMERAL_REPLY", "UPDATE_MESSAGE", "DEFERRED_REPLY");

    public void validate(OutboundResponsePayload payload, String rawJson) {
        var missing = new ArrayList<String>();

        if (payload.responseType() == null || payload.responseType().isBlank()) {
            missing.add("responseType");
            throw new PayloadValidationException(
                    "responseType ausente", missing, rawJson);
        }

        if (!VALID_TYPES.contains(payload.responseType())) {
            throw new PayloadValidationException(
                    "responseType desconhecido: " + payload.responseType(), missing, rawJson);
        }

        boolean hasToken     = payload.interactionToken() != null && !payload.interactionToken().isBlank();
        boolean hasChannelId = payload.channelId() != null && !payload.channelId().isBlank();
        boolean hasMessageId = payload.messageId() != null && !payload.messageId().isBlank();
        boolean hasChannel   = hasChannelId && (hasMessageId || "REPLY".equals(payload.responseType()));
        if (!hasToken && !hasChannel) {
            missing.add("interactionToken or (channelId + messageId)");
        }

        if ("UPDATE_MESSAGE".equals(payload.responseType()) || "DEFERRED_UPDATE".equals(payload.responseType())) {
            if (payload.messageId() == null || payload.messageId().isBlank()) {
                missing.add("messageId");
            }
        }

        if (CONTENT_REQUIRED_TYPES.contains(payload.responseType()) && !payload.hasContent()) {
            missing.add("content");
            missing.add("embeds");
            missing.add("attachments");
            missing.add("components");
        }

        if (Boolean.TRUE.equals(payload.componentsV2()) && !payload.hasComponents()
                && CONTENT_REQUIRED_TYPES.contains(payload.responseType())) {
            missing.add("components");
        }

        if (!missing.isEmpty()) {
            throw new PayloadValidationException(
                    "campos obrigatórios ausentes para " + payload.responseType(), missing, rawJson);
        }

        if (payload.usesComponentsV2()) {
            var conflicting = new ArrayList<String>();
            if (payload.content() != null && !payload.content().isBlank()) conflicting.add("content");
            if (payload.embeds() != null && !payload.embeds().isEmpty()) conflicting.add("embeds");
            if (!conflicting.isEmpty()) {
                throw new PayloadValidationException(
                        "components V2 não aceita content nem embeds", conflicting, rawJson);
            }
        }
    }
}
