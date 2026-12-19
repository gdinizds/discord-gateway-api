package com.discord.gateway.unit;

import com.discord.gateway.dispatcher.ResponseValidator;
import com.discord.gateway.model.OutboundResponsePayload;
import com.discord.gateway.model.PayloadValidationException;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatNoException;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class ResponseValidatorTest {

    private final ResponseValidator validator = new ResponseValidator();

    @Test
    void validReplyPayloadPasses() {
        var payload = new OutboundResponsePayload(
                "REPLY", "token123", null, null, "Hello!", null, null, null, "corr-id");
        assertThatNoException().isThrownBy(() -> validator.validate(payload, "{}"));
    }

    @Test
    void missingResponseTypeIsRejected() {
        var payload = new OutboundResponsePayload(
                null, "token123", null, null, "Hello!", null, null, null, null);
        assertThatThrownBy(() -> validator.validate(payload, "{}"))
                .isInstanceOf(PayloadValidationException.class)
                .satisfies(ex -> assertThat(((PayloadValidationException) ex).getMissingFields())
                        .contains("responseType"));
    }

    @Test
    void unknownResponseTypeIsRejected() {
        var payload = new OutboundResponsePayload(
                "UNKNOWN_TYPE", "token123", null, null, "Hello!", null, null, null, null);
        assertThatThrownBy(() -> validator.validate(payload, "{}"))
                .isInstanceOf(PayloadValidationException.class)
                .satisfies(ex -> assertThat(((PayloadValidationException) ex).getReason())
                        .contains("responseType"));
    }

    @Test
    void updateMessageWithoutInteractionTokenIsRejected() {
        // no interactionToken and no channelId — both routing paths absent
        var payload = new OutboundResponsePayload(
                "UPDATE_MESSAGE", null, "msg123", null, "Content", null, null, null, null);
        assertThatThrownBy(() -> validator.validate(payload, "{}"))
                .isInstanceOf(PayloadValidationException.class)
                .satisfies(ex -> assertThat(((PayloadValidationException) ex).getMissingFields())
                        .anySatisfy(f -> assertThat(f).contains("interactionToken")));
    }

    @Test
    void updateMessageWithoutMessageIdIsRejected() {
        var payload = new OutboundResponsePayload(
                "UPDATE_MESSAGE", "token123", null, null, "Content", null, null, null, null);
        assertThatThrownBy(() -> validator.validate(payload, "{}"))
                .isInstanceOf(PayloadValidationException.class)
                .satisfies(ex -> assertThat(((PayloadValidationException) ex).getMissingFields())
                        .contains("messageId"));
    }

    @Test
    void missingContentAndEmbedsIsRejected() {
        var payload = new OutboundResponsePayload(
                "REPLY", "token123", null, null, null, null, null, null, null);
        assertThatThrownBy(() -> validator.validate(payload, "{}"))
                .isInstanceOf(PayloadValidationException.class)
                .satisfies(ex -> assertThat(((PayloadValidationException) ex).getMissingFields())
                        .containsAnyOf("content", "embeds"));
    }

    @Test
    void validEphemeralReplyPasses() {
        var payload = new OutboundResponsePayload(
                "EPHEMERAL_REPLY", "token123", null, null, "Only you can see this", null, null, null, null);
        assertThatNoException().isThrownBy(() -> validator.validate(payload, "{}"));
    }

    @Test
    void deferredReplyWithoutContentIsRejected() {
        // DEFERRED_REPLY sends a followup to a previously-deferred interaction — content required
        var payload = new OutboundResponsePayload(
                "DEFERRED_REPLY", "token123", null, null, null, null, null, null, null);
        assertThatThrownBy(() -> validator.validate(payload, "{}"))
                .isInstanceOf(PayloadValidationException.class)
                .satisfies(ex -> assertThat(((PayloadValidationException) ex).getMissingFields())
                        .containsAnyOf("content", "embeds"));
    }

    @Test
    void deferredUpdateWithoutContentPasses() {
        // DEFERRED_UPDATE edits the original message; empty content = keep as-is (valid Discord behavior)
        var payload = new OutboundResponsePayload(
                "DEFERRED_UPDATE", "token123", "msg123", null, null, null, null, null, null);
        assertThatNoException().isThrownBy(() -> validator.validate(payload, "{}"));
    }

    @Test
    void replyMissingBothRoutingPathsIsRejected() {
        // neither interactionToken nor channelId+messageId provided
        var payload = new OutboundResponsePayload(
                "REPLY", null, null, null, "Hello!", null, null, null, null);
        assertThatThrownBy(() -> validator.validate(payload, "{}"))
                .isInstanceOf(PayloadValidationException.class)
                .satisfies(ex -> assertThat(((PayloadValidationException) ex).getMissingFields())
                        .anySatisfy(f -> assertThat(f).contains("interactionToken")));
    }

    @Test
    void channelReplyWithoutReferencedMessagePasses() {
        var payload = new OutboundResponsePayload(
                "REPLY", null, null, "800000000000000001", "⏰ <@1> lembrete", null, null, null, null);
        assertThatNoException().isThrownBy(() -> validator.validate(payload, "{}"));
    }

    @Test
    void channelUpdateWithoutMessageIdIsRejected() {
        var payload = new OutboundResponsePayload(
                "UPDATE_MESSAGE", null, null, "800000000000000001", "Content", null, null, null, null);
        assertThatThrownBy(() -> validator.validate(payload, "{}"))
                .isInstanceOf(PayloadValidationException.class);
    }
    @Test
    void componentsV2PayloadWithoutContentPasses() {
        var payload = new OutboundResponsePayload(
                "REPLY", "token123", null, null, null, null, null, true, "corr-id",
                List.of(Map.of("type", 17, "components", List.of(Map.of("type", 10, "content", "oi")))), true);
        assertThatNoException().isThrownBy(() -> validator.validate(payload, "{}"));
    }

    @Test
    void componentsV2WithEmbedsIsRejected() {
        var payload = new OutboundResponsePayload(
                "REPLY", "token123", null, null, "texto", List.of(Map.of("title", "x")), null, true, "corr-id",
                List.of(Map.of("type", 10, "content", "oi")), null);
        assertThatThrownBy(() -> validator.validate(payload, "{}"))
                .isInstanceOf(PayloadValidationException.class)
                .satisfies(ex -> assertThat(((PayloadValidationException) ex).getMissingFields())
                        .containsExactly("content", "embeds"));
    }

    @Test
    void componentsV2FlagWithoutComponentsIsRejected() {
        var payload = new OutboundResponsePayload(
                "REPLY", "token123", null, null, "texto", null, null, true, "corr-id", null, true);
        assertThatThrownBy(() -> validator.validate(payload, "{}"))
                .isInstanceOf(PayloadValidationException.class)
                .satisfies(ex -> assertThat(((PayloadValidationException) ex).getMissingFields())
                        .contains("components"));
    }

    @Test
    void legacyEmbedWithActionRowStaysV1() {
        var payload = new OutboundResponsePayload(
                "REPLY", "token123", null, null, null, List.of(Map.of("title", "x")), null, true, "corr-id",
                List.of(Map.of("type", 1, "components", List.of(Map.of("type", 2, "custom_id", "a", "label", "A")))));
        assertThat(payload.usesComponentsV2()).isFalse();
        assertThatNoException().isThrownBy(() -> validator.validate(payload, "{}"));
    }
}
