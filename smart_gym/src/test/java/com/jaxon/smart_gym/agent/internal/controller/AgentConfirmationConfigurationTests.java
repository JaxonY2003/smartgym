package com.jaxon.smart_gym.agent.internal.controller;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.mock;

import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.ConfigDataApplicationContextInitializer;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

import com.jaxon.smart_gym.agent.internal.service.AgentConfirmationService;

/** Load the real application.yml so HTTP tests cannot hide a missing deployment flag. */
class AgentConfirmationConfigurationTests {
    private final ApplicationContextRunner runner = new ApplicationContextRunner()
            .withInitializer(new ConfigDataApplicationContextInitializer())
            .withUserConfiguration(AgentConfirmationController.class)
            .withBean(AgentConfirmationService.class, () -> mock(AgentConfirmationService.class));

    @Test
    void applicationConfigurationRegistersConfirmationEndpoint() {
        runner.run(context -> {
            assertNull(context.getStartupFailure());
            assertEquals(Boolean.TRUE, context.getEnvironment()
                    .getProperty("smartgym.agent.confirmation.enabled", Boolean.class));
            assertEquals(1, context.getBeansOfType(AgentConfirmationController.class).size());
        });
    }

    @Test
    void confirmationEndpointCanStillBeDisabledExplicitly() {
        runner.withPropertyValues("smartgym.agent.confirmation.enabled=false").run(context -> {
            assertNull(context.getStartupFailure());
            assertTrue(context.getBeansOfType(AgentConfirmationController.class).isEmpty());
        });
    }

    @Test
    void environmentPlaceholderCanDisableConfirmationEndpoint() {
        runner.withPropertyValues("SMARTGYM_AGENT_CONFIRMATION_ENABLED=false").run(context -> {
            assertNull(context.getStartupFailure());
            assertEquals(Boolean.FALSE, context.getEnvironment()
                    .getProperty("smartgym.agent.confirmation.enabled", Boolean.class));
            assertTrue(context.getBeansOfType(AgentConfirmationController.class).isEmpty());
        });
    }
}
