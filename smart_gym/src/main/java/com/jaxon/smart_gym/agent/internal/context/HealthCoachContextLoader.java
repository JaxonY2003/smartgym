package com.jaxon.smart_gym.agent.internal.context;

import java.time.LocalDate;

public interface HealthCoachContextLoader {

    HealthCoachContext load(
            Long userId,
            LocalDate targetDate,
            String timezone);
}
