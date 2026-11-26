package com.jaxon.smart_gym.profile.internal.controller;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import java.util.List;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.security.web.method.annotation.AuthenticationPrincipalArgumentResolver;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import com.jaxon.smart_gym.common.exception.BusinessException;
import com.jaxon.smart_gym.common.exception.GlobalExceptionHandler;
import com.jaxon.smart_gym.profile.internal.dto.request.ReplaceUserEquipmentRequest;
import com.jaxon.smart_gym.profile.internal.dto.response.UserEquipmentResponse;
import com.jaxon.smart_gym.profile.internal.service.UserEquipmentService;

class UserEquipmentControllerTests {

    private UserEquipmentService service;
    private MockMvc mvc;

    @BeforeEach
    void setUp() {
        service = mock(UserEquipmentService.class);
        mvc = MockMvcBuilders.standaloneSetup(new UserEquipmentController(service))
                .setCustomArgumentResolvers(new AuthenticationPrincipalArgumentResolver())
                .setControllerAdvice(new GlobalExceptionHandler())
                .build();
        Jwt jwt = Jwt.withTokenValue("test-only")
                .header("alg", "HS256")
                .subject("1001")
                .build();
        SecurityContextHolder.getContext().setAuthentication(new JwtAuthenticationToken(jwt));
    }

    @AfterEach
    void tearDown() {
        SecurityContextHolder.clearContext();
    }

    @Test
    void requestPreservesQuantityAndUsesJwtUser() throws Exception {
        when(service.replaceConfiguration(eq(1001L), any())).thenReturn(new UserEquipmentResponse(true,
                List.of(new UserEquipmentResponse.EquipmentItem(2L, "哑铃", 2, "ACTIVE"))));
        mvc.perform(put("/api/v1/member/equipment")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"items":[{"equipmentId":2,"quantity":2}]}
                                """))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.success").value(true))
                .andExpect(jsonPath("$.code").value("OK"))
                .andExpect(jsonPath("$.data.items[0].quantity").value(2));
        ArgumentCaptor<ReplaceUserEquipmentRequest> captor =
                ArgumentCaptor.forClass(ReplaceUserEquipmentRequest.class);
        verify(service).replaceConfiguration(eq(1001L), captor.capture());
        assertEquals(2, captor.getValue().items().getFirst().quantity());
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "{}",
            "{\"items\":null}",
            "{\"items\":[null]}",
            "{\"items\":[{\"equipmentId\":2}]}",
            "{\"items\":[{\"equipmentId\":2,\"quantity\":0}]}",
            "{\"items\":[{\"equipmentId\":2,\"quantity\":-1}]}"
    })
    void rejectsInvalidRequestBeforeInvokingService(String content) throws Exception {
        mvc.perform(put("/api/v1/member/equipment")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(content))
                .andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.code").value("VALIDATION_ERROR"));
        verifyNoInteractions(service);
    }

    @Test
    void emptyArrayIsAnExplicitConfiguration() throws Exception {
        when(service.replaceConfiguration(eq(1001L), any()))
                .thenReturn(new UserEquipmentResponse(true, List.of()));
        mvc.perform(put("/api/v1/member/equipment")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"items\":[]}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.configured").value(true))
                .andExpect(jsonPath("$.data.items").isEmpty());
    }

    @ParameterizedTest
    @ValueSource(strings = {"1.5", "2.0", "2147483648", "\"2\"", "true", "{}", "[]"})
    void rejectsNonIntegerOrOverflowingQuantity(String quantity) throws Exception {
        mvc.perform(put("/api/v1/member/equipment")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"items\":[{\"equipmentId\":2,\"quantity\":" + quantity + "}]}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("MALFORMED_REQUEST"));
        verifyNoInteractions(service);
    }

    @Test
    void getReturnsUnconfiguredStateForJwtUser() throws Exception {
        when(service.getConfiguration(1001L))
                .thenReturn(new UserEquipmentResponse(false, List.of()));
        mvc.perform(get("/api/v1/member/equipment"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.configured").value(false))
                .andExpect(jsonPath("$.data.items").isEmpty());
        verify(service).getConfiguration(1001L);
    }

    @Test
    void inactiveEquipmentErrorUsesApiEnvelope() throws Exception {
        when(service.replaceConfiguration(eq(1001L), any())).thenThrow(new BusinessException(
                "EQUIPMENT_UNAVAILABLE", "器械已停用", HttpStatus.CONFLICT));
        mvc.perform(put("/api/v1/member/equipment")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"items\":[{\"equipmentId\":2,\"quantity\":2}]}"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.success").value(false))
                .andExpect(jsonPath("$.code").value("EQUIPMENT_UNAVAILABLE"));
    }

    @Test
    void missingPrincipalCannotSelectAnotherUser() throws Exception {
        SecurityContextHolder.clearContext();
        mvc.perform(get("/api/v1/member/equipment"))
                .andExpect(status().isUnauthorized());
        verifyNoInteractions(service);
    }
}
