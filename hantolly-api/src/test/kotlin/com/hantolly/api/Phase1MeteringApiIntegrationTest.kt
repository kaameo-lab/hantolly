package com.hantolly.api

import com.hantolly.api.auth.ApiKeyScope
import com.hantolly.api.auth.TenantApiKeyRepository
import com.hantolly.core.UuidV7
import com.hantolly.model.MarginQueryResponse
import com.hantolly.model.UsageReportResponse
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.testcontainers.service.connection.ServiceConnection
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc
import org.springframework.http.MediaType
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.delete
import org.springframework.test.web.servlet.get
import org.springframework.test.web.servlet.post
import org.springframework.test.web.servlet.put
import org.testcontainers.junit.jupiter.Container
import org.testcontainers.junit.jupiter.Testcontainers
import org.testcontainers.postgresql.PostgreSQLContainer
import tools.jackson.databind.ObjectMapper
import java.util.UUID
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

@SpringBootTest
@AutoConfigureMockMvc
@Testcontainers
class Phase1MeteringApiIntegrationTest {
    companion object {
        @Container
        @ServiceConnection
        @JvmStatic
        val postgres: PostgreSQLContainer =
            PostgreSQLContainer("postgres:16-alpine")
                .withDatabaseName("hantolly_api_test")
                .withUsername("hantolly")
                .withPassword("hantolly")
    }

    @Autowired
    private lateinit var mockMvc: MockMvc

    @Autowired
    private lateinit var apiKeyRepo: TenantApiKeyRepository

    @Autowired
    private lateinit var jdbc: JdbcClient

    @Autowired
    private lateinit var objectMapper: ObjectMapper

    private lateinit var tenantId: UUID
    private lateinit var adminKey: String
    private lateinit var serverKey: String

    @BeforeEach
    fun initKeys() {
        tenantId = UuidV7.generate()
        adminKey = apiKeyRepo.issueKey(tenantId, ApiKeyScope.ADMIN)
        serverKey = apiKeyRepo.issueKey(tenantId, ApiKeyScope.SERVER)
    }

    @Test
    fun `enforces auth scopes, idempotency, 3 pricing rules, 3-tier cost, and margin grouping`() {
        // 1. Missing Authorization -> 401 RFC 9457 ProblemDetail
        mockMvc
            .post("/api/v1/rate") {
                contentType = MediaType.APPLICATION_JSON
                content = """{"feature":"doc.summary"}"""
            }.andExpect {
                status { isUnauthorized() }
                content { contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON) }
                jsonPath("$.type") { value("https://hantolly.com/errors/unauthorized") }
                jsonPath("$.title") { value("Unauthorized") }
                jsonPath("$.status") { value(401) }
                jsonPath("$.instance") { value("/api/v1/rate") }
                jsonPath("$.code") { value("UNAUTHORIZED") }
            }

        // 2. SERVER key cannot write ADMIN catalog -> 403 RFC 9457 ProblemDetail
        mockMvc
            .put("/api/v1/price-books/doc.summary") {
                header("Authorization", "Bearer $serverKey")
                contentType = MediaType.APPLICATION_JSON
                content = """{"rule":"FIXED_PER_REQUEST","credits":"10","effectiveFrom":"2027-01-01T00:00:00Z"}"""
            }.andExpect {
                status { isForbidden() }
                content { contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON) }
                jsonPath("$.type") { value("https://hantolly.com/errors/forbidden-scope") }
                jsonPath("$.status") { value(403) }
                jsonPath("$.code") { value("FORBIDDEN_SCOPE") }
                jsonPath("$.details.required_scope") { value("ADMIN") }
            }

        // 3. ADMIN sets up plan, 3 pricing rules, and model cost catalog
        mockMvc
            .put("/api/v1/plans/personal") {
                header("Authorization", "Bearer $adminKey")
                contentType = MediaType.APPLICATION_JSON
                content = """{"unitAmountMinor":10000,"unitCredits":"1000"}"""
            }.andExpect { status { isOk() } }

        mockMvc
            .put("/api/v1/price-books/doc.summary") {
                header("Authorization", "Bearer $adminKey")
                contentType = MediaType.APPLICATION_JSON
                content = """{"rule":"FIXED_PER_REQUEST","credits":"10","effectiveFrom":"2027-01-01T00:00:00Z"}"""
            }.andExpect { status { isOk() } }

        mockMvc
            .put("/api/v1/price-books/image.generate") {
                header("Authorization", "Bearer $adminKey")
                contentType = MediaType.APPLICATION_JSON
                content = """{"rule":"QUANTITY_X_UNIT","creditsPerUnit":"50","effectiveFrom":"2027-01-01T00:00:00Z"}"""
            }.andExpect { status { isOk() } }

        mockMvc
            .put("/api/v1/price-books/report.generate") {
                header("Authorization", "Bearer $adminKey")
                contentType = MediaType.APPLICATION_JSON
                content =
                    """
                    {
                      "rule": "MODEL_TOKEN_RATES",
                      "rates": {
                        "small-model": { "input": "0.0001", "output": "0.0005" },
                        "large-model": { "input": "0.0005", "output": "0.004" }
                      },
                      "effectiveFrom": "2027-01-01T00:00:00Z"
                    }
                    """.trimIndent()
            }.andExpect { status { isOk() } }

        mockMvc
            .put("/api/v1/model-price-books/large-model") {
                header("Authorization", "Bearer $adminKey")
                contentType = MediaType.APPLICATION_JSON
                content = """{"inputUsdPer1m":"3","outputUsdPer1m":"15","effectiveFrom":"2027-01-01T00:00:00Z"}"""
            }.andExpect { status { isOk() } }

        // Assign customer to plan
        mockMvc
            .put("/api/v1/customers/user_kim") {
                header("Authorization", "Bearer $serverKey")
                contentType = MediaType.APPLICATION_JSON
                content = """{"planCode":"personal"}"""
            }.andExpect { status { isOk() } }

        // 4. Dry-run POST /v1/rate writes nothing
        mockMvc
            .post("/api/v1/rate") {
                header("Authorization", "Bearer $serverKey")
                contentType = MediaType.APPLICATION_JSON
                content = """{"feature":"image.generate","quantity":2,"occurredAt":"2027-01-02T00:00:00Z"}"""
            }.andExpect {
                status { isOk() }
                jsonPath("$.credits") { value("100") }
            }
        val countAfterRate =
            jdbc
                .sql("SELECT COUNT(*) FROM usage_event WHERE tenant_id = :t")
                .param("t", tenantId)
                .query(Long::class.java)
                .single()
        assertEquals(0L, countAfterRate)

        // 5. POST /v1/usage without Idempotency-Key -> 400
        val reportPayload =
            """
            {
              "customerId": "user_kim",
              "feature": "report.generate",
              "requestId": "req_report_1",
              "memberId": "emp_42",
              "tags": { "project": "q1-report" },
              "usage": [
                { "node": "planner",  "model": "small-model", "inputTokens": 1200, "outputTokens": 300 },
                { "node": "writer",   "model": "large-model", "inputTokens": 8000, "outputTokens": 3500 },
                { "node": "reviewer", "model": "small-model", "inputTokens": 4000, "outputTokens": 200, "costUsd": "0.001" }
              ],
              "occurredAt": "2027-01-02T09:00:00Z"
            }
            """.trimIndent()

        mockMvc
            .post("/api/v1/usage") {
                header("Authorization", "Bearer $serverKey")
                contentType = MediaType.APPLICATION_JSON
                content = reportPayload
            }.andExpect {
                status { isBadRequest() }
                jsonPath("$.code") { value("MISSING_IDEMPOTENCY_KEY") }
            }

        // 6. Valid POST /v1/usage -> 18.77 credits, 1 UNPRICED (planner), 1 COMPUTED (writer = $0.0765), 1 REPORTED (reviewer = $0.001)
        val firstJson =
            mockMvc
                .post("/api/v1/usage") {
                    header("Authorization", "Bearer $serverKey")
                    header("Idempotency-Key", "idem_report_1")
                    contentType = MediaType.APPLICATION_JSON
                    content = reportPayload
                }.andExpect {
                    status { isOk() }
                    jsonPath("$.credits") { value("18.77") }
                    jsonPath("$.estRevenueMinor") { value(187) }
                    jsonPath("$.costUsd") { value("0.0775") }
                    jsonPath("$.unpricedCalls") { value(1) }
                    jsonPath("$.nodes[0].costSource") { value("UNPRICED") }
                    jsonPath("$.nodes[1].costSource") { value("COMPUTED") }
                    jsonPath("$.nodes[2].costSource") { value("REPORTED") }
                }.andReturn()
                .response.contentAsString

        val firstRes = objectMapper.readValue(firstJson, UsageReportResponse::class.java)

        // Duplicate Idempotency-Key with same payload replays identically
        val replayJson =
            mockMvc
                .post("/api/v1/usage") {
                    header("Authorization", "Bearer $serverKey")
                    header("Idempotency-Key", "idem_report_1")
                    contentType = MediaType.APPLICATION_JSON
                    content = reportPayload
                }.andExpect { status { isOk() } }
                .andReturn()
                .response.contentAsString
        val replayRes = objectMapper.readValue(replayJson, UsageReportResponse::class.java)
        assertEquals(firstRes.usageEventId, replayRes.usageEventId)

        // Same Idempotency-Key with different payload -> 409 RFC 9457 ProblemDetail
        mockMvc
            .post("/api/v1/usage") {
                header("Authorization", "Bearer $serverKey")
                header("Idempotency-Key", "idem_report_1")
                contentType = MediaType.APPLICATION_JSON
                content = """{"customerId":"user_kim","feature":"doc.summary","occurredAt":"2027-01-02T09:00:00Z"}"""
            }.andExpect {
                status { isConflict() }
                content { contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON) }
                jsonPath("$.type") { value("https://hantolly.com/errors/idempotency-conflict") }
                jsonPath("$.status") { value(409) }
                jsonPath("$.instance") { value("/api/v1/usage") }
                jsonPath("$.code") { value("IDEMPOTENCY_CONFLICT") }
            }

        // Fixed-per-request feature with a node (non-token rule -> node revenue must be NULL in group=node)
        mockMvc
            .post("/api/v1/usage") {
                header("Authorization", "Bearer $serverKey")
                header("Idempotency-Key", "idem_summary_1")
                contentType = MediaType.APPLICATION_JSON
                content =
                    """
                    {
                      "customerId": "user_kim",
                      "feature": "doc.summary",
                      "requestId": "req_summary_1",
                      "tags": { "project": "q1-report" },
                      "usage": [
                        { "node": "summarizer", "model": "large-model", "inputTokens": 1000, "outputTokens": 200 }
                      ],
                      "occurredAt": "2027-01-02T10:00:00Z"
                    }
                    """.trimIndent()
            }.andExpect {
                status { isOk() }
                jsonPath("$.credits") { value("10") }
            }

        // Override revenue for req_report_1 via POST /v1/revenue-events (actual 250 minor instead of 187 plan estimate)
        mockMvc
            .post("/api/v1/revenue-events") {
                header("Authorization", "Bearer $serverKey")
                header("Idempotency-Key", "idem_rev_1")
                contentType = MediaType.APPLICATION_JSON
                content =
                    """
                    {
                      "events": [
                        {
                          "sourceEventId": "rev_src_1",
                          "requestId": "req_report_1",
                          "customerId": "user_kim",
                          "planCode": "personal",
                          "feature": "report.generate",
                          "credits": "18.77",
                          "estRevenueMinor": 250,
                          "occurredAt": "2027-01-02T09:00:00Z"
                        }
                      ]
                    }
                    """.trimIndent()
            }.andExpect {
                status { isOk() }
                jsonPath("$.accepted") { value(1) }
            }

        // 7. Margin query by feature: report.generate uses overridden 250 minor (not 187, not 437!)
        val byFeatureJson =
            mockMvc
                .get("/api/v1/margin") {
                    header("Authorization", "Bearer $serverKey")
                    param("from", "2027-01-01T00:00:00Z")
                    param("to", "2027-01-03T00:00:00Z")
                    param("group", "feature")
                }.andExpect { status { isOk() } }
                .andReturn()
                .response.contentAsString
        val byFeature = objectMapper.readValue(byFeatureJson, MarginQueryResponse::class.java)
        val reportRow = byFeature.rows.first { it.groupKey == "report.generate" }
        assertEquals(250L, reportRow.estRevenueMinor)
        assertEquals("0.0775", reportRow.costUsd)
        assertEquals(1L, reportRow.unpricedCalls)
        // No Display Exchange Rate yet: USD cost is reported, converted cost and net margin stay empty (ADR-0007)
        assertNull(reportRow.costMinor)
        assertNull(reportRow.marginMinor)
        assert(reportRow.unconvertedCalls > 0L)

        // Invalid display rates are rejected; SERVER keys cannot set them
        for (bad in listOf("0", "-1", "1400.1234567", "abc")) {
            mockMvc
                .put("/api/v1/display-exchange-rates") {
                    header("Authorization", "Bearer $adminKey")
                    contentType = MediaType.APPLICATION_JSON
                    content = """{"minorPerUsd":"$bad","effectiveFrom":"2027-01-01T00:00:00Z"}"""
                }.andExpect {
                    status { isBadRequest() }
                    jsonPath("$.code") { value("INVALID_AMOUNT") }
                }
        }
        mockMvc
            .put("/api/v1/display-exchange-rates") {
                header("Authorization", "Bearer $serverKey")
                contentType = MediaType.APPLICATION_JSON
                content = """{"minorPerUsd":"1400","effectiveFrom":"2027-01-01T00:00:00Z"}"""
            }.andExpect { status { isForbidden() } }

        // KRW 1,400/USD from Jan 1, KRW 1,500/USD from Jan 2 09:30 (after report.generate at 09:00)
        for ((rate, from) in listOf("1400" to "2027-01-01T00:00:00Z", "1500.5" to "2027-01-02T09:30:00Z")) {
            mockMvc
                .put("/api/v1/display-exchange-rates") {
                    header("Authorization", "Bearer $adminKey")
                    contentType = MediaType.APPLICATION_JSON
                    content = """{"minorPerUsd":"$rate","effectiveFrom":"$from"}"""
                }.andExpect {
                    status { isOk() }
                    jsonPath("$.minorPerUsd") { value(rate) }
                }
        }

        val convertedJson =
            mockMvc
                .get("/api/v1/margin") {
                    header("Authorization", "Bearer $serverKey")
                    param("from", "2027-01-01T00:00:00Z")
                    param("to", "2027-01-03T00:00:00Z")
                    param("group", "feature")
                }.andExpect { status { isOk() } }
                .andReturn()
                .response.contentAsString
        val converted = objectMapper.readValue(convertedJson, MarginQueryResponse::class.java)
        assertEquals(listOf("1400", "1500.5"), converted.displayExchangeRates.map { it.minorPerUsd })
        val convertedReport = converted.rows.first { it.groupKey == "report.generate" }
        // $0.0775 at KRW 1,400 = 108.5 (fractions kept); margin 250 - 108.5 = 141.5
        assertEquals("108.5", convertedReport.costMinor)
        assertEquals("141.5", convertedReport.marginMinor)
        assertEquals(0L, convertedReport.unconvertedCalls)

        // Margin query by node: writer (token rule) has attributed revenue; summarizer (fixed rule) has null revenue
        val byNodeJson =
            mockMvc
                .get("/api/v1/margin") {
                    header("Authorization", "Bearer $serverKey")
                    param("from", "2027-01-01T00:00:00Z")
                    param("to", "2027-01-03T00:00:00Z")
                    param("group", "node")
                }.andExpect { status { isOk() } }
                .andReturn()
                .response.contentAsString
        val byNode = objectMapper.readValue(byNodeJson, MarginQueryResponse::class.java)
        val writerNode = byNode.rows.first { it.groupKey == "writer" }
        val summarizerNode = byNode.rows.first { it.groupKey == "summarizer" }
        assertNotNull(writerNode.estRevenueMinor)
        assertEquals("0.0765", writerNode.costUsd)
        assertNull(summarizerNode.estRevenueMinor)

        // Margin query by tag:project
        val byTagJson =
            mockMvc
                .get("/api/v1/margin") {
                    header("Authorization", "Bearer $serverKey")
                    param("from", "2027-01-01T00:00:00Z")
                    param("to", "2027-01-03T00:00:00Z")
                    param("group", "tag:project")
                }.andExpect { status { isOk() } }
                .andReturn()
                .response.contentAsString
        val byTag = objectMapper.readValue(byTagJson, MarginQueryResponse::class.java)
        assertEquals(1, byTag.rows.size)
        assertEquals("q1-report", byTag.rows.first().groupKey)
        assertEquals(2L, byTag.rows.first().requests)
        assertEquals(350L, byTag.rows.first().estRevenueMinor) // 250 (overridden) + 100 (doc.summary 10 * 10)
    }

    @Test
    fun `framework-raised errors carry a code matching their status`() {
        mockMvc
            .get("/api/v1/no-such-endpoint") { header("Authorization", "Bearer $serverKey") }
            .andExpect {
                status { isNotFound() }
                content { contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON) }
                jsonPath("$.code") { value("NOT_FOUND") }
                jsonPath("$.type") { value("https://hantolly.com/errors/not-found") }
                jsonPath("$.title") { value("Not Found") }
            }
        mockMvc
            .delete("/api/v1/rate") { header("Authorization", "Bearer $serverKey") }
            .andExpect {
                status { isMethodNotAllowed() }
                jsonPath("$.code") { value("METHOD_NOT_ALLOWED") }
            }
        mockMvc
            .post("/api/v1/rate") {
                header("Authorization", "Bearer $serverKey")
                contentType = MediaType.TEXT_PLAIN
                content = "feature=doc.summary"
            }.andExpect {
                status { isUnsupportedMediaType() }
                jsonPath("$.code") { value("UNSUPPORTED_MEDIA_TYPE") }
            }
        mockMvc
            .post("/api/v1/rate") {
                header("Authorization", "Bearer $serverKey")
                contentType = MediaType.APPLICATION_JSON
                content = "{not json"
            }.andExpect {
                status { isBadRequest() }
                jsonPath("$.code") { value("VALIDATION_ERROR") }
            }
    }

    @Test
    fun `springdoc serves generated OpenAPI yaml documenting all api v1 endpoints`() {
        val yaml =
            mockMvc
                .get("/v3/api-docs.yaml")
                .andExpect { status { isOk() } }
                .andReturn()
                .response.contentAsString

        assert(yaml.contains("/api/v1/usage:")) { "Expected /api/v1/usage in OpenAPI spec" }
        assert(yaml.contains("/api/v1/margin:")) { "Expected /api/v1/margin in OpenAPI spec" }
        assert(yaml.contains("/api/v1/price-books/{feature}:")) { "Expected /api/v1/price-books/{feature} in OpenAPI spec" }
        assert(yaml.contains("Idempotency-Key")) { "Expected Idempotency-Key header in OpenAPI spec" }
    }
}
