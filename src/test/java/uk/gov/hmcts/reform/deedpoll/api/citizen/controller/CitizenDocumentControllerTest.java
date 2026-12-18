package uk.gov.hmcts.reform.deedpoll.api.citizen.controller;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.jayway.jsonpath.JsonPath;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.request.MockMultipartHttpServletRequestBuilder;
import uk.gov.hmcts.reform.authorisation.filters.ServiceAuthFilter;
import uk.gov.hmcts.reform.ccd.document.am.feign.CaseDocumentClientApi;
import uk.gov.hmcts.reform.deedpoll.auth.StubIdam;
import uk.gov.hmcts.reform.deedpoll.auth.StubS2s;
import uk.gov.hmcts.reform.deedpoll.config.AbstractPostgresContainerTest;
import uk.gov.hmcts.reform.deedpoll.domain.citizen.CitizenDraftExpiry;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * A citizen's evidence on their own draft (plan 20261214-citizen-5a, Task 2), through the full chain and PostgreSQL,
 * with staging switched on over the CDAM store. Nothing here reaches CDAM: an upload is only staged.
 */
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
@SpringBootTest(properties = {
    "deedpoll.documents.store=cdam", "case_document_am.url=http://localhost:4455",
    "deedpoll.documents.staging.enabled=true",
    "deedpoll.documents.staging.max-total-bytes=26214400",
    "deedpoll.documents.staging.record-max-files=2",
    "deedpoll.documents.staging.record-max-bytes=26214400",
    "deedpoll.documents.staging.record-expiry=1h",
    "deedpoll.documents.staging.cleanup-interval-ms=3600000",
    "deedpoll.documents.staging.cleanup-rows=2",
    "deedpoll.documents.staging.cleanup-bytes=26214400",
    "deedpoll.documents.staging.cleanup-time=2s"
})
@AutoConfigureMockMvc
@ActiveProfiles("test")
class CitizenDocumentControllerTest extends AbstractPostgresContainerTest {

    private static final String PATH = "/citizen/applications";
    private static final String WEB = "deed-poll-web-s2s-token";
    private static final String AUDIENCE = "deed-poll-web";
    private static final String SUPPORTING = "ajuploadsupporting_multiupload_1";
    private static final String CONSENT = "consentlettertolodgeonbehalfofanadult_multiupload_1";
    private static final String MINOR_CONSENT = "minorsconsentletter_multiupload_1";
    private static final String COURT = "courtconsiderationdocuments_multiupload_1";
    private static final String SECRET_NAME = "zq9-private-passport-scan.pdf";
    private static final byte[] PDF = "%PDF-1.4\n1 0 obj << /Type /Catalog >> endobj\n%%EOF\n"
        .getBytes(StandardCharsets.US_ASCII);
    private static final byte[] PNG = {(byte) 137, 80, 78, 71, 13, 10, 26, 10, 0, 0, 0, 13};

    private static final StubIdam IDAM = new StubIdam();
    private static final StubS2s S2S = new StubS2s();

    static {
        IDAM.start();
        S2S.start();
    }

    @AfterAll
    static void stop() {
        IDAM.stop();
        S2S.stop();
    }

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        registry.add("idam.api.issuer-url", IDAM::issuerUrl);
        registry.add("idam.api.audiences", () -> StubIdam.AUDIENCE);
        registry.add("idam.api.citizen-audiences", () -> AUDIENCE);
        registry.add("idam.s2s-auth.url", S2S::baseUrl);
    }

    @MockitoBean
    private CaseDocumentClientApi cdam;
    @Autowired
    private MockMvc mvc;
    @Autowired
    private JdbcTemplate jdbc;
    @Autowired
    private CitizenDraftExpiry expiry;

    private String uid;

    @BeforeEach
    void setUp() {
        jdbc.update("DELETE FROM deedpoll_stagedpayload p USING deedpoll_ownedstage s "
            + "WHERE s.id = p.id AND s.\"ownerKind\" = 'DRAFT'");
        jdbc.update("DELETE FROM deedpoll_ownedstage WHERE \"ownerKind\" = 'DRAFT'");
        jdbc.update("DELETE FROM deedpoll_citizen_application");
        S2S.reset();
        S2S.token(WEB, "deed_poll_web");
        IDAM.stubDefaults();
        uid = "citizen-" + UUID.randomUUID();
        signIn(uid);
    }

    private void signIn(String as) {
        IDAM.stubUserInfoBody("{\"sub\": \"%s\", \"uid\": \"%s\"}".formatted(StubIdam.SUBJECT, as));
    }

    private <T extends MockHttpServletRequestBuilder> T as(T request) {
        HttpHeaders headers = new HttpHeaders();
        headers.set(ServiceAuthFilter.AUTHORISATION, "Bearer " + WEB);
        headers.setBearerAuth(IDAM.accessToken(c -> c.audience(AUDIENCE).jwtID(UUID.randomUUID().toString())));
        request.headers(headers);
        return request;
    }

    private String draft() throws Exception {
        MvcResult result = mvc.perform(as(post(PATH)).contentType(MediaType.APPLICATION_JSON)
                .content("{\"answers\":{\"forename\":\"Ann\"},\"progress\":[]}"))
            .andExpect(status().isCreated()).andReturn();
        return JsonPath.read(result.getResponse().getContentAsString(), "$.id");
    }

    private MockMultipartHttpServletRequestBuilder uploadRequest(String draft, String field, String key,
                                                                 MockMultipartFile file) {
        MockMultipartHttpServletRequestBuilder request = multipart(PATH + "/" + draft + "/documents");
        if (file != null) {
            request.file(file);
        }
        if (field != null) {
            request.param("field", field);
        }
        if (key != null) {
            request.header("Idempotency-Key", key);
        }
        return as(request);
    }

    private ResultActions upload(String draft, String field, String key, MockMultipartFile file) throws Exception {
        return mvc.perform(uploadRequest(draft, field, key, file));
    }

    private static MockMultipartFile pdf(String name) {
        return new MockMultipartFile("file", name, "application/pdf", PDF);
    }

    private String uploaded(String draft, String field) throws Exception {
        MvcResult result = upload(draft, field, UUID.randomUUID().toString(), pdf("evidence.pdf"))
            .andExpect(status().isCreated()).andReturn();
        return JsonPath.read(result.getResponse().getContentAsString(), "$.id");
    }

    @Test
    @DisplayName("an upload is 201 in snake_case, listed in upload order, and publishes nothing else")
    void uploadAndList() throws Exception {
        String draft = draft();
        MvcResult first = upload(draft, SUPPORTING, UUID.randomUUID().toString(), pdf("birth certificate.pdf"))
            .andExpect(status().isCreated())
            .andExpect(header().string(HttpHeaders.CACHE_CONTROL, "no-store"))
            .andExpect(jsonPath("$.field").value(SUPPORTING))
            .andExpect(jsonPath("$.name").value("birth certificate.pdf"))
            .andExpect(jsonPath("$.mime_type").value("application/pdf"))
            .andExpect(jsonPath("$.size_bytes").value(PDF.length)).andReturn();
        java.util.Map<String, Object> body = JsonPath.read(first.getResponse().getContentAsString(), "$");
        assertThat(body.keySet()).containsExactlyInAnyOrder("id", "field", "name", "mime_type", "size_bytes");
        upload(draft, CONSENT, UUID.randomUUID().toString(),
            new MockMultipartFile("file", "C:\\Users\\ann\\letter.png", "image/png; charset=binary", PNG))
            .andExpect(status().isCreated())
            .andExpect(jsonPath("$.name").value("letter.png"))
            .andExpect(jsonPath("$.mime_type").value("image/png"));

        mvc.perform(as(get(PATH + "/" + draft + "/documents"))).andExpect(status().isOk())
            .andExpect(jsonPath("$.length()").value(2))
            .andExpect(jsonPath("$[0].id").value((String) body.get("id")))
            .andExpect(jsonPath("$[0].field").value(SUPPORTING))
            .andExpect(jsonPath("$[1].field").value(CONSENT));
    }

    @Test
    @DisplayName("a minor's consent letter is 201 under its own field and listed with it")
    void minorConsentLetter() throws Exception {
        String draft = draft();
        upload(draft, MINOR_CONSENT, UUID.randomUUID().toString(), pdf("letter.pdf"))
            .andExpect(status().isCreated())
            .andExpect(jsonPath("$.field").value(MINOR_CONSENT));
        mvc.perform(as(get(PATH + "/" + draft + "/documents"))).andExpect(status().isOk())
            .andExpect(jsonPath("$.length()").value(1))
            .andExpect(jsonPath("$[0].field").value(MINOR_CONSENT));
    }

    @Test
    @DisplayName("evidence for a request to the court is 201 under its own field, listed, and removed")
    void courtConsiderationEvidence() throws Exception {
        String draft = draft();
        MvcResult created = upload(draft, COURT, UUID.randomUUID().toString(), pdf("evidence.pdf"))
            .andExpect(status().isCreated())
            .andExpect(jsonPath("$.field").value(COURT)).andReturn();
        String id = JsonPath.read(created.getResponse().getContentAsString(), "$.id");
        mvc.perform(as(get(PATH + "/" + draft + "/documents"))).andExpect(status().isOk())
            .andExpect(jsonPath("$.length()").value(1))
            .andExpect(jsonPath("$[0].field").value(COURT));
        mvc.perform(as(delete(PATH + "/" + draft + "/documents/" + id))).andExpect(status().isNoContent());
        mvc.perform(as(get(PATH + "/" + draft + "/documents"))).andExpect(jsonPath("$.length()").value(0));
        assertThat(payloads(draft)).isZero();
    }

    @Test
    @DisplayName("the same key and bytes again is 200 with the same body; the same key with other bytes is 409")
    void idempotency() throws Exception {
        String draft = draft();
        String key = UUID.randomUUID().toString();
        String created = upload(draft, SUPPORTING, key, pdf("a.pdf")).andExpect(status().isCreated())
            .andReturn().getResponse().getContentAsString();
        String replayed = upload(draft, SUPPORTING, key, pdf("a.pdf")).andExpect(status().isOk())
            .andReturn().getResponse().getContentAsString();
        assertThat(replayed).isEqualTo(created);

        upload(draft, SUPPORTING, key, new MockMultipartFile("file", "a.pdf", "application/pdf",
            "%PDF-1.7\n%%EOF\n".getBytes(StandardCharsets.US_ASCII)))
            .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("OPERATION_REUSED"));
        upload(draft, CONSENT, key, pdf("a.pdf"))
            .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("OPERATION_REUSED"));
        assertThat(stages(draft)).isEqualTo(1);

        // A key whose file was removed names nothing live: not answered as if it were stored.
        String id = JsonPath.read(created, "$.id");
        mvc.perform(as(delete(PATH + "/" + draft + "/documents/" + id))).andExpect(status().isNoContent());
        upload(draft, SUPPORTING, key, pdf("a.pdf"))
            .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("OPERATION_REUSED"));
    }

    @Test
    @DisplayName("a crafted field, a missing key and a malformed key are 400 naming the part, and store nothing")
    void fieldAndKey() throws Exception {
        String draft = draft();
        upload(draft, "ajuploadsupporting_multiupload_2", UUID.randomUUID().toString(), pdf("a.pdf"))
            .andExpect(status().isBadRequest()).andExpect(jsonPath("$.errors[0].field").value("field"));
        upload(draft, null, UUID.randomUUID().toString(), pdf("a.pdf"))
            .andExpect(status().isBadRequest()).andExpect(jsonPath("$.errors[0].field").value("field"));
        mvc.perform(uploadRequest(draft, SUPPORTING, UUID.randomUUID().toString(), pdf("a.pdf"))
                .param("field", CONSENT))
            .andExpect(status().isBadRequest()).andExpect(jsonPath("$.errors[0].field").value("field"));
        upload(draft, SUPPORTING, null, pdf("a.pdf"))
            .andExpect(status().isBadRequest()).andExpect(jsonPath("$.errors[0].field").value("Idempotency-Key"));
        upload(draft, SUPPORTING, "1-1-1-1-1", pdf("a.pdf"))
            .andExpect(status().isBadRequest()).andExpect(jsonPath("$.errors[0].field").value("Idempotency-Key"));
        assertThat(stages(draft)).isZero();
    }

    @Test
    @DisplayName("a renamed .exe declared as PDF is DOCUMENT_CONTENT; a wrong type, empty and over 7 MB have codes")
    void contentChecks() throws Exception {
        String draft = draft();
        byte[] exe = {'M', 'Z', (byte) 0x90, 0, 3, 0, 0, 0, 4, 0};
        upload(draft, SUPPORTING, UUID.randomUUID().toString(),
            new MockMultipartFile("file", "invoice.pdf", "application/pdf", exe))
            .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("DOCUMENT_CONTENT"));
        upload(draft, SUPPORTING, UUID.randomUUID().toString(),
            new MockMultipartFile("file", "setup.exe", "application/x-msdownload", exe))
            .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("DOCUMENT_TYPE"));
        upload(draft, SUPPORTING, UUID.randomUUID().toString(),
            new MockMultipartFile("file", "empty.pdf", "application/pdf", new byte[0]))
            .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("DOCUMENT_EMPTY"));
        upload(draft, SUPPORTING, UUID.randomUUID().toString(), null)
            .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("DOCUMENT_EMPTY"));
        byte[] big = new byte[7340033];
        System.arraycopy(PDF, 0, big, 0, PDF.length);
        upload(draft, SUPPORTING, UUID.randomUUID().toString(),
            new MockMultipartFile("file", "big.pdf", "application/pdf", big))
            .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("DOCUMENT_TOO_LARGE"));
        MvcResult refused = upload(draft, SUPPORTING, UUID.randomUUID().toString(),
            new MockMultipartFile("file", SECRET_NAME, "application/pdf", exe)).andReturn();
        assertThat(refused.getResponse().getContentAsString()).doesNotContain(SECRET_NAME);
        assertThat(stages(draft)).isZero();
    }

    @Test
    @DisplayName("removal is 204, 204 again, and frees the file's place; an unknown file is 404")
    void removal() throws Exception {
        String draft = draft();
        String id = uploaded(draft, SUPPORTING);
        mvc.perform(as(delete(PATH + "/" + draft + "/documents/" + id))).andExpect(status().isNoContent());
        mvc.perform(as(delete(PATH + "/" + draft + "/documents/" + id))).andExpect(status().isNoContent());
        mvc.perform(as(get(PATH + "/" + draft + "/documents"))).andExpect(jsonPath("$.length()").value(0));
        assertThat(payloads(draft)).isZero();
        mvc.perform(as(delete(PATH + "/" + draft + "/documents/" + UUID.randomUUID())))
            .andExpect(status().isNotFound());
        mvc.perform(as(delete(PATH + "/" + draft + "/documents/not-an-id"))).andExpect(status().isNotFound());
    }

    @Test
    @DisplayName("another citizen's, a submitted and an expired draft are 404 on all three routes")
    void notTheCallersLiveDraft() throws Exception {
        String other = draft();
        String othersFile = uploaded(other, SUPPORTING);
        signIn("someone-else-" + uid);
        refusedEverywhere(other, othersFile);
        assertThat(stages(other)).isEqualTo(1);

        signIn(uid);
        String submitted = draft();
        String submittedFile = uploaded(submitted, SUPPORTING);
        jdbc.update("UPDATE deedpoll_citizen_application SET submitted_at = now() WHERE id = ?::uuid", submitted);
        refusedEverywhere(submitted, submittedFile);

        String expired = draft();
        String expiredFile = uploaded(expired, SUPPORTING);
        jdbc.update("UPDATE deedpoll_citizen_application SET expires_at = now() - interval '1 minute' "
            + "WHERE id = ?::uuid", expired);
        refusedEverywhere(expired, expiredFile);
        refusedEverywhere(UUID.randomUUID().toString(), UUID.randomUUID().toString());
        assertThat(live(expired)).as("nothing was removed").isEqualTo(1);
    }

    private void refusedEverywhere(String draft, String file) throws Exception {
        upload(draft, SUPPORTING, UUID.randomUUID().toString(), pdf("a.pdf")).andExpect(status().isNotFound());
        mvc.perform(as(get(PATH + "/" + draft + "/documents"))).andExpect(status().isNotFound());
        mvc.perform(as(delete(PATH + "/" + draft + "/documents/" + file))).andExpect(status().isNotFound());
    }

    @Test
    @DisplayName("S2S alone, with no citizen bearer, is 401 on all three routes")
    void serviceAloneIsUnauthorised() throws Exception {
        String draft = draft();
        String file = uploaded(draft, SUPPORTING);
        mvc.perform(multipart(PATH + "/" + draft + "/documents").file(pdf("a.pdf")).param("field", SUPPORTING)
                .header("Idempotency-Key", UUID.randomUUID().toString())
                .header(ServiceAuthFilter.AUTHORISATION, "Bearer " + WEB))
            .andExpect(status().isUnauthorized());
        mvc.perform(get(PATH + "/" + draft + "/documents").header(ServiceAuthFilter.AUTHORISATION, "Bearer " + WEB))
            .andExpect(status().isUnauthorized());
        mvc.perform(delete(PATH + "/" + draft + "/documents/" + file)
                .header(ServiceAuthFilter.AUTHORISATION, "Bearer " + WEB))
            .andExpect(status().isUnauthorized());
        assertThat(live(draft)).isEqualTo(1);
    }

    @Test
    @DisplayName("deleting the draft and expiring it each discard its files and leave no payload")
    void draftDeleteAndExpiryDiscardFiles() throws Exception {
        String deleted = draft();
        uploaded(deleted, SUPPORTING);
        uploaded(deleted, CONSENT);
        mvc.perform(as(delete(PATH + "/" + deleted))).andExpect(status().isNoContent());
        assertThat(live(deleted)).isZero();
        assertThat(stages(deleted)).as("the stages stay as Removed evidence").isEqualTo(2);
        assertThat(payloads(deleted)).isZero();

        String expired = draft();
        uploaded(expired, SUPPORTING);
        jdbc.update("UPDATE deedpoll_citizen_application SET expires_at = now() - interval '1 minute' "
            + "WHERE id = ?::uuid", expired);
        expiry.run();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM deedpoll_citizen_application WHERE id = ?::uuid",
            Integer.class, expired)).isZero();
        assertThat(live(expired)).isZero();
        assertThat(payloads(expired)).isZero();
    }

    @Test
    @DisplayName("uploads and removals are audited with the field name only; no file name in a log line or audit row")
    void auditedWithoutTheFileName() throws Exception {
        Logger root = (Logger) LoggerFactory.getLogger(org.slf4j.Logger.ROOT_LOGGER_NAME);
        ListAppender<ILoggingEvent> logs = new ListAppender<>();
        logs.start();
        root.addAppender(logs);
        String draft;
        try {
            draft = draft();
            MvcResult stored = upload(draft, CONSENT, UUID.randomUUID().toString(), pdf(SECRET_NAME))
                .andExpect(status().isCreated()).andReturn();
            String id = JsonPath.read(stored.getResponse().getContentAsString(), "$.id");
            upload(draft, SUPPORTING, UUID.randomUUID().toString(),
                new MockMultipartFile("file", SECRET_NAME, "application/pdf", new byte[]{'M', 'Z', 0}))
                .andExpect(status().isBadRequest());
            mvc.perform(as(delete(PATH + "/" + draft + "/documents/" + id))).andExpect(status().isNoContent());
        } finally {
            root.detachAppender(logs);
        }
        assertThat(logs.list).allSatisfy(event -> assertThat(event.getFormattedMessage())
            .doesNotContain(SECRET_NAME).doesNotContain(uid));

        List<java.util.Map<String, Object>> events = jdbc.queryForList("SELECT action, actor_id, actor_name, "
            + "fields::text AS fields, coalesce(detail::text, '') AS detail, case_id FROM deedpoll_audit_event "
            + "WHERE entity_type = 'CitizenApplication' AND entity_id = ? AND action LIKE 'CITIZEN_DOCUMENT%' "
            + "ORDER BY id", draft);
        assertThat(events).extracting(e -> e.get("action"))
            .containsExactly("CITIZEN_DOCUMENT_UPLOADED", "CITIZEN_DOCUMENT_REMOVED");
        assertThat(events).allSatisfy(e -> {
            assertThat(e.get("actor_id")).isEqualTo(uid);
            assertThat(e.get("actor_name")).isEqualTo("Citizen");
            assertThat(e.get("case_id")).isNull();
            assertThat(e.get("fields")).isEqualTo("{" + CONSENT + "}");
            assertThat(e.get("detail")).isEqualTo("");
        });
        assertThat(jdbc.queryForObject("SELECT count(*) FROM deedpoll_audit_event e WHERE e::text LIKE ?",
            Integer.class, "%" + SECRET_NAME + "%")).isZero();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM deedpoll_audit_event_value v WHERE v::text LIKE ?",
            Integer.class, "%" + SECRET_NAME + "%")).isZero();
    }

    private int stages(String draft) {
        return jdbc.queryForObject("SELECT count(*) FROM deedpoll_ownedstage WHERE \"ownerKind\" = 'DRAFT' "
            + "AND \"ownerId\" = ?", Integer.class, draft);
    }

    private int live(String draft) {
        return jdbc.queryForObject("SELECT count(*) FROM deedpoll_ownedstage WHERE \"ownerKind\" = 'DRAFT' "
            + "AND \"ownerId\" = ? AND state = 'Staged'", Integer.class, draft);
    }

    private int payloads(String draft) {
        return jdbc.queryForObject("SELECT count(*) FROM deedpoll_stagedpayload p JOIN deedpoll_ownedstage s "
            + "ON s.id = p.id WHERE s.\"ownerKind\" = 'DRAFT' AND s.\"ownerId\" = ?", Integer.class, draft);
    }
}
