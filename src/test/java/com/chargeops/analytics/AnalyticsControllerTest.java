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
class AnalyticsControllerTest {

    private static final String ROOT = "/api/admin/analytics";

    @Autowired
    private WebApplicationContext context;

    @Autowired
    private JwtProperties jwt;

    private MockMvc mvc;
    private String adminToken;

    @BeforeEach
    void setUp() {
        mvc = MockMvcBuilders.webAppContextSetup(context).build();
        adminToken = JwtUtil.createJWT(jwt.getAdminSecretKey(), 60_000, Map.of(JwtClaimsConstant.STAFF_ID, 1L));
    }

    @Test
    void overviewRequiresStaffToken() throws Exception {
        mvc.perform(get(ROOT + "/overview")).andExpect(status().isUnauthorized());
    }

    @Test
    void modelUnavailableDoesNotAffectOverview() throws Exception {
        mvc.perform(post(ROOT + "/ask").header(jwt.getAdminTokenName(), adminToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"question":"上周各站收款多少","paymentScope":"REAL"}
                                """))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(0));

        mvc.perform(get(ROOT + "/overview").header(jwt.getAdminTokenName(), adminToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(1))
                .andExpect(jsonPath("$.data.query.groupBy").value("TOTAL"))
                .andExpect(jsonPath("$.data.query.paymentScope").value("REAL"))
                .andExpect(jsonPath("$.data.query.metrics.length()").value(4));
    }
}
