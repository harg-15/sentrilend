package com.sentrilend.web;

import com.jayway.jsonpath.JsonPath;
import com.sentrilend.PostgresTest;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;
import org.testcontainers.junit.jupiter.EnabledIfDockerAvailable;

import static org.hamcrest.Matchers.greaterThan;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

/** Who can reach what, through the real filter chain and real logins. */
@EnabledIfDockerAvailable
class ApiSecurityTest extends PostgresTest {

    private static final String NEW_ADMIN = """
            {"username":"mallory","email":"mallory@example.com","password":"password123","role":"ADMIN"}""";

    @Autowired private WebApplicationContext context;
    @Autowired private JdbcTemplate jdbc;
    @Autowired private com.sentrilend.service.BorrowerService borrowers;
    private MockMvc mvc;

    @BeforeEach
    void setUp() {
        mvc = MockMvcBuilders.webAppContextSetup(context).apply(SecurityMockMvcConfigurers.springSecurity()).build();
    }

    private String login(String username) throws Exception {
        String body = mvc.perform(post("/api/auth/login").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"username\":\"%s\",\"password\":\"sentrilend-demo\"}".formatted(username)))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        return "Bearer " + JsonPath.read(body, "$.token");
    }

    @Test
    void pageAndHealthCheckArePublic_dataIsNot() throws Exception {
        mvc.perform(get("/index.html")).andExpect(status().isOk());
        mvc.perform(get("/app.js")).andExpect(status().isOk());
        mvc.perform(get("/actuator/health")).andExpect(status().isOk());
        mvc.perform(get("/api/loans")).andExpect(status().isUnauthorized());
        mvc.perform(get("/actuator/prometheus")).andExpect(status().isUnauthorized());
        mvc.perform(get("/api/loans").header("Authorization", "Bearer nonsense")).andExpect(status().isUnauthorized());
    }

    @Test
    void nobodyCanMakeThemselvesAnAdmin() throws Exception {
        mvc.perform(post("/api/auth/register").contentType(MediaType.APPLICATION_JSON).content(NEW_ADMIN))
                .andExpect(status().isUnauthorized());
        mvc.perform(post("/api/auth/register").header("Authorization", login("demo_officer"))
                        .contentType(MediaType.APPLICATION_JSON).content(NEW_ADMIN))
                .andExpect(status().isForbidden());
    }

    @Test
    void disabledUsersTokenStopsWorking() throws Exception {
        String analyst = login("demo_analyst");
        jdbc.update("UPDATE users SET enabled = false WHERE username = 'demo_analyst'");
        try {
            mvc.perform(get("/api/loans").header("Authorization", analyst)).andExpect(status().isUnauthorized());
        } finally {
            jdbc.update("UPDATE users SET enabled = true WHERE username = 'demo_analyst'");
        }
    }

    @Test
    void badRequestsAreTheCallersFault_notServerErrors() throws Exception {
        String officer = login("demo_officer");
        mvc.perform(get("/api/loans?riskTier=NOPE").header("Authorization", officer)).andExpect(status().isBadRequest());
        mvc.perform(get("/api/loans/abc").header("Authorization", officer)).andExpect(status().isBadRequest());
        mvc.perform(post("/api/repayments").header("Authorization", officer)
                .contentType(MediaType.APPLICATION_JSON).content("{oops")).andExpect(status().isBadRequest());
        mvc.perform(delete("/api/loans").header("Authorization", officer)).andExpect(status().isMethodNotAllowed());
        mvc.perform(get("/actuator/prometheus").header("Authorization", officer)).andExpect(status().isForbidden());
    }

    @Test
    void paymentAboveWhatIsDue_orDatedInTheFuture_isRefused() throws Exception {
        String officer = login("demo_officer");
        Long id = jdbc.queryForObject("SELECT max(id) FROM loan_installments WHERE status = 'PENDING'", Long.class);
        String body = "{\"installmentId\":%d,\"amountPaid\":%s,\"paymentDate\":\"%s\"}";
        mvc.perform(post("/api/repayments").header("Authorization", officer).contentType(MediaType.APPLICATION_JSON)
                .content(body.formatted(id, "99999999", java.time.LocalDate.now()))).andExpect(status().isBadRequest());
        mvc.perform(post("/api/repayments").header("Authorization", officer).contentType(MediaType.APPLICATION_JSON)
                .content(body.formatted(id, "10", java.time.LocalDate.now().plusDays(1)))).andExpect(status().isBadRequest());
    }

    @Test
    void officersOnlySeeAndChangeTheirOwnAlerts() throws Exception {
        String officer = login("demo_officer");
        Long me = jdbc.queryForObject("SELECT id FROM users WHERE username = 'demo_officer'", Long.class);
        Long someoneElse = jdbc.queryForObject("SELECT id FROM users WHERE username = 'demo_analyst'", Long.class);
        mvc.perform(get("/api/alerts/officer/" + me).header("Authorization", officer)).andExpect(status().isOk());
        mvc.perform(get("/api/alerts/officer/" + someoneElse).header("Authorization", officer)).andExpect(status().isForbidden());

        Long alert = jdbc.queryForObject("SELECT min(id) FROM risk_alerts", Long.class);
        jdbc.update("UPDATE risk_alerts SET assigned_officer_id = ? WHERE id = ?", someoneElse, alert);
        try {
            mvc.perform(patch("/api/alerts/" + alert + "/status").header("Authorization", officer)
                    .contentType(MediaType.APPLICATION_JSON).content("{\"status\":\"RESOLVED\"}")).andExpect(status().isForbidden());
        } finally {
            jdbc.update("UPDATE risk_alerts SET assigned_officer_id = ? WHERE id = ?", me, alert);
        }
    }

    @Test
    void borrowerWithLoansCannotBeDeleted() {
        Long id = jdbc.queryForObject("SELECT min(borrower_id) FROM loans", Long.class);
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> borrowers.deleteBorrower(id))
                .isInstanceOf(com.sentrilend.exception.BadRequestException.class);
    }

    @Test
    void wrongPassword_isUnauthorized() throws Exception {
        mvc.perform(post("/api/auth/login").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"username\":\"demo_officer\",\"password\":\"wrong\"}"))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void analystReadsTheDashboardButCannotUploadPayments() throws Exception {
        String analyst = login("demo_analyst");
        // Twice each: the first read fills the Redis cache, the second comes from it.
        for (int read = 0; read < 2; read++) {
            mvc.perform(get("/api/portfolio/latest").header("Authorization", analyst))
                    .andExpect(status().isOk()).andExpect(jsonPath("$.npaCount", greaterThan(0)));
            mvc.perform(get("/api/portfolio/history").header("Authorization", analyst))
                    .andExpect(status().isOk()).andExpect(jsonPath("$.length()").value(30));
        }
        mvc.perform(get("/api/alerts").header("Authorization", analyst))
                .andExpect(status().isOk()).andExpect(jsonPath("$.length()", greaterThan(0)));
        mvc.perform(multipart("/api/settlements/batch").file(new MockMultipartFile("file", "a.csv", "text/csv", "x".getBytes()))
                .header("Authorization", analyst)).andExpect(status().isForbidden());
    }

    @Test
    void officerUploadIsAcceptedAtOnce_andAnEmptyFileIsRejected() throws Exception {
        String officer = login("demo_officer");
        mvc.perform(multipart("/api/settlements/batch")
                        .file(new MockMultipartFile("file", "a.csv", "text/csv", "bad row".getBytes()))
                        .header("Authorization", officer))
                .andExpect(status().isAccepted()).andExpect(jsonPath("$.totalRecords").value(1));
        mvc.perform(multipart("/api/settlements/batch")
                        .file(new MockMultipartFile("file", "a.csv", "text/csv", new byte[0]))
                        .header("Authorization", officer))
                .andExpect(status().isBadRequest());
    }

    @Test
    void panNumberIsMasked() throws Exception {
        mvc.perform(get("/api/borrowers").header("Authorization", login("demo_analyst")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].panNumber").value("******0001"));
    }

    @Test
    void listsComeInPages() throws Exception {
        String analyst = login("demo_analyst");
        mvc.perform(get("/api/loans?size=5&page=1").header("Authorization", analyst))
                .andExpect(status().isOk())
                .andExpect(header().string("X-Total-Count", "24"))
                .andExpect(jsonPath("$.length()").value(5))
                .andExpect(jsonPath("$[0].emiAmount", greaterThan(0.0)));
        mvc.perform(get("/api/borrowers?size=5&page=4").header("Authorization", analyst))
                .andExpect(status().isOk()).andExpect(jsonPath("$.length()").value(4));
        mvc.perform(get("/api/loans?size=-3&page=-1").header("Authorization", analyst))
                .andExpect(status().isOk()).andExpect(jsonPath("$.length()").value(1));
    }

    @Test
    void sameReferenceSentTwiceThroughTheApi_isRecordedOnce() throws Exception {
        String officer = login("demo_officer");
        Long id = jdbc.queryForObject("SELECT max(id) FROM loan_installments WHERE status = 'PENDING'", Long.class);
        String body = "{\"installmentId\":%d,\"amountPaid\":10,\"paymentDate\":\"%s\",\"externalReferenceId\":\"form-1\"}"
                .formatted(id, java.time.LocalDate.now());
        for (int send = 0; send < 2; send++) {
            mvc.perform(post("/api/repayments").header("Authorization", officer)
                    .contentType(MediaType.APPLICATION_JSON).content(body)).andExpect(status().isCreated());
        }
        org.assertj.core.api.Assertions.assertThat(jdbc.queryForObject(
                "SELECT count(*) FROM repayments WHERE installment_id = ?", Long.class, id)).isEqualTo(1);
    }
}
