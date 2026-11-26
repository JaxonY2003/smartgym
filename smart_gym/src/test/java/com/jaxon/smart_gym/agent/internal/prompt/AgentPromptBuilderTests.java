package com.jaxon.smart_gym.agent.internal.prompt;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;

import org.junit.jupiter.api.Test;

import com.jaxon.smart_gym.agent.internal.context.HealthCoachContext;
import com.jaxon.smart_gym.agent.internal.domain.AgentMessageRole;
import com.jaxon.smart_gym.agent.internal.model.AgentChatMessage;
import com.jaxon.smart_gym.agent.internal.model.AgentPrompt;

class AgentPromptBuilderTests {

    private final AgentPromptBuilder builder = new AgentPromptBuilder();

    @Test
    void formatsHealthContextAsStableReadableFields() {
        HealthCoachContext context = new HealthCoachContext(
                1001L,
                LocalDate.of(2026, 11, 8),
                "Asia/Shanghai",
                "MALE",
                30,
                new BigDecimal("175"),
                new BigDecimal("70"),
                "BEGINNER",
                4,
                60,
                List.of("增肌"),
                List.of(new HealthCoachContext.HealthConstraintSnapshot(
                        "PAIN", "膝盖", "MEDIUM", "避免跳跃")),
                true,
                List.of(new HealthCoachContext.EquipmentSnapshot(2L, "哑铃", 4)),
                List.of(12L, 13L));

        AgentPrompt prompt = builder.build(
                "今天怎么练？",
                context,
                List.of(new AgentChatMessage(AgentMessageRole.USER, "之前的消息")));

        assertTrue(prompt.systemPrompt().contains("训练目标：增肌"));
        assertTrue(prompt.systemPrompt().contains("哑铃（数量=4）"));
        assertTrue(prompt.systemPrompt().contains("健康限制：类型=PAIN"));
        assertTrue(prompt.systemPrompt().contains("最近训练动作 ID：12、13"));
        assertFalse(prompt.systemPrompt().contains("HealthCoachContext["));
        assertTrue(prompt.history().size() == 1);
    }
}
