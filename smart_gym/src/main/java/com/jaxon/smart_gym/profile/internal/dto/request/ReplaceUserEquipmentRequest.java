package com.jaxon.smart_gym.profile.internal.dto.request;

import java.util.List;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import tools.jackson.core.JsonParser;
import tools.jackson.core.JsonToken;
import tools.jackson.databind.DeserializationContext;
import tools.jackson.databind.ValueDeserializer;
import tools.jackson.databind.annotation.JsonDeserialize;

public record ReplaceUserEquipmentRequest(
        @NotNull(message = "器械列表不能为空，清空配置请传空数组")
        List<@NotNull(message = "器械项不能为空") @Valid EquipmentItem> items) {

    public record EquipmentItem(
            @NotNull(message = "器械 ID 不能为空")
            @Positive(message = "器械 ID 必须大于 0")
            Long equipmentId,

            @NotNull(message = "器械数量不能为空")
            @Positive(message = "器械数量必须大于 0")
            @JsonDeserialize(using = QuantityDeserializer.class)
            Integer quantity) {
    }

    /**
     * 数量只接受 JSON 整数，避免把 1.5 静默截断为 1。
     */
    public static final class QuantityDeserializer extends ValueDeserializer<Integer> {

        @Override
        public Integer deserialize(JsonParser parser, DeserializationContext context) {
            if (!parser.hasToken(JsonToken.VALUE_NUMBER_INT)) {
                return context.reportInputMismatch(Integer.class, "器械数量必须是 JSON 整数");
            }
            return parser.getIntValue();
        }
    }
}
