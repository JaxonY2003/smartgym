package com.jaxon.smart_gym.common.exception;

import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.mock.web.MockServletContext;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.context.support.AnnotationConfigWebApplicationContext;
import org.springframework.web.servlet.NoHandlerFoundException;
import org.springframework.web.servlet.config.annotation.EnableWebMvc;
import org.springframework.web.servlet.config.annotation.ResourceHandlerRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;
import org.springframework.web.servlet.resource.NoResourceFoundException;

/** Exercise real MVC routing failures, not a mocked service's response. */
class GlobalExceptionHandlerTests {
    private AnnotationConfigWebApplicationContext context;

    @AfterEach
    void tearDown() {
        if (context != null) context.close();
    }

    @Test
    void missingConfirmationEndpointIs404InsteadOf500() throws Exception {
        mvc(true).perform(post("/api/v1/agent/runs/run_missing/confirm")
                        .header("X-Request-Id", "tr_missing_confirm")
                        .contentType("application/json")
                        .content("{\"accepted\":true,\"draftType\":\"WORKOUT_PLAN\"}"))
                .andExpect(result -> assertInstanceOf(NoResourceFoundException.class, result.getResolvedException()))
                .andExpect(status().isNotFound())
                .andExpect(content().contentTypeCompatibleWith("application/json"))
                .andExpect(jsonPath("$.success").value(false))
                .andExpect(jsonPath("$.code").value("RESOURCE_NOT_FOUND"))
                .andExpect(jsonPath("$.traceId").value("tr_missing_confirm"));
    }

    @Test
    void missingStaticResourceIs404() throws Exception {
        mvc(true).perform(get("/missing-asset.js"))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("RESOURCE_NOT_FOUND"));
    }

    @Test
    void missingHandlerWithoutResourceFallbackIs404() throws Exception {
        mvc(false).perform(get("/api/v1/missing"))
                .andExpect(result -> assertInstanceOf(NoHandlerFoundException.class, result.getResolvedException()))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("RESOURCE_NOT_FOUND"));
    }

    @Test
    void unexpectedServerFailureStillReturns500() throws Exception {
        mvc(true).perform(get("/__test/failure"))
                .andExpect(status().isInternalServerError())
                .andExpect(jsonPath("$.code").value("INTERNAL_ERROR"));
    }

    private MockMvc mvc(boolean withResources) {
        context = new AnnotationConfigWebApplicationContext();
        context.setServletContext(new MockServletContext());
        context.register(MvcConfiguration.class);
        if (withResources) context.register(ResourceConfiguration.class);
        context.refresh();
        return MockMvcBuilders.webAppContextSetup(context).build();
    }

    @Configuration(proxyBeanMethods = false)
    @EnableWebMvc
    static class MvcConfiguration {
        @Bean GlobalExceptionHandler exceptionHandler() { return new GlobalExceptionHandler(); }
        @Bean FailureController failureController() { return new FailureController(); }
    }

    @Configuration(proxyBeanMethods = false)
    static class ResourceConfiguration implements WebMvcConfigurer {
        @Override
        public void addResourceHandlers(ResourceHandlerRegistry registry) {
            registry.addResourceHandler("/**").addResourceLocations("classpath:/static/");
        }
    }

    @RestController
    static class FailureController {
        @GetMapping("/__test/failure")
        void fail() { throw new IllegalStateException("synthetic server failure"); }
    }
}
