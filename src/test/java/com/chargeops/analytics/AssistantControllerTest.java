package com.chargeops.analytics;

import com.chargeops.constant.JwtClaimsConstant;
import com.chargeops.properties.JwtProperties;
import com.chargeops.utils.JwtUtil;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;

import java.util.Map;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest(properties = "chargeops.assistant.deepseek.api-key=")
class AssistantControllerTest {

    @Autowired
    WebApplicationContext context;

    @Autowired
    JwtProperties jwt;

    MockMvc mvc;
    String token;

    @BeforeEach
    void setUp() {
        mvc = MockMvcBuilders.webAppContextSetup(context).build();
        token = JwtUtil.createJWT(jwt.getAdminSecretKey(), 60_000, Map.of(JwtClaimsConstant.STAFF_ID, 1L));
    }

    @Test
    void statusAndChatRequireStaffLogin() throws Exception {
        mvc.perform(get("/api/admin/assistant/status")).andExpect(status().isUnauthorized());
        mvc.perform(post("/api/admin/assistant/chat").contentType(MediaType.APPLICATION_JSON)
                .content("""
                        {"question":"今天充电量"}
                        """)).andExpect(status().isUnauthorized());
    }

    @Test
    void unconfiguredModelReportsStatusAndFailsWithoutCallingNetwork() throws Exception {
        mvc.perform(get("/api/admin/assistant/status").header(jwt.getAdminTokenName(), token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.configured").value(false));
        mvc.perform(post("/api/admin/assistant/chat").header(jwt.getAdminTokenName(), token)
                        .contentType(MediaType.APPLICATION_JSON).content("""
                                {"question":"今天充电量"}
                                """))
                .andExpect(jsonPath("$.code").value(0))
                .andExpect(jsonPath("$.msg").value("DeepSeek 尚未配置，请在后端设置 DEEPSEEK_API_KEY。"));
    }
}
