package com.getjobs.application.controller;

import com.getjobs.application.service.AiService;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.util.Map;

import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class AiConfigControllerTest {

    @Test
    void testConnectionEndpointReturnsSuccessAndValidationErrors() throws Exception {
        AiService aiService = mock(AiService.class);
        AiConfigController controller = new AiConfigController();
        ReflectionTestUtils.setField(controller, "aiService", aiService);
        MockMvc mockMvc = MockMvcBuilders.standaloneSetup(controller).build();

        when(aiService.testConnection("https://opencode.ai/zen/go/v1", "sk-test", "glm-5", null))
                .thenReturn(Map.of(
                        "reply", "OK",
                        "model", "glm-5",
                        "endpoint", "https://opencode.ai/zen/go/v1/chat/completions",
                        "latencyMs", 123L
                ));

        mockMvc.perform(post("/api/ai/test")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"baseUrl":"https://opencode.ai/zen/go/v1","apiKey":"sk-test","model":"glm-5"}
                                """))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.success").value(true))
                .andExpect(jsonPath("$.data.reply").value("OK"))
                .andExpect(jsonPath("$.data.model").value("glm-5"))
                .andExpect(jsonPath("$.data.latencyMs").value(123));

        when(aiService.testConnection("", "sk-test", "glm-5", null))
                .thenThrow(new IllegalArgumentException("缺少必要配置: BASE_URL"));

        mockMvc.perform(post("/api/ai/test")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"baseUrl":"","apiKey":"sk-test","model":"glm-5"}
                                """))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.success").value(false))
                .andExpect(jsonPath("$.message").value("缺少必要配置: BASE_URL"));
    }
}
