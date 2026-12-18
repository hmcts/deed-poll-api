package uk.gov.hmcts.reform.deedpoll.domain.gazette;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import uk.gov.hmcts.reform.deedpoll.config.AbstractPostgresContainerTest;
import uk.gov.hmcts.reform.deedpoll.domain.auth.CurrentUser;
import uk.gov.hmcts.reform.deedpoll.domain.auth.Role;
import uk.gov.hmcts.reform.deedpoll.notify.StubNotify;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.post;
import static com.github.tomakehurst.wiremock.client.WireMock.urlPathEqualTo;
import static org.assertj.core.api.Assertions.assertThat;

/** Real PostgreSQL and a Notify HTTP stub: delivery, settlement and recovery of a resend. */
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.NONE, properties = {
    "deedpoll.gazette.enabled=true",
    "notify.email-reply-to-id=10000000-0000-0000-0000-000000000001", "notify.document-retention-weeks=4",
    "notify.templates.gazette=20000000-0000-0000-0000-000000000001",
    "notify.templates.gazette-four-sheets=20000000-0000-0000-0000-000000000002"
})
class GazetteResendDeliveryTest extends AbstractPostgresContainerTest {
    private static final String SUBJECT = "gazette-resend-delivery-test";
    private static final CurrentUser TEAM_LEADER =
        CurrentUser.currentUser(List.of(Role.TEAM_LEADER), "Gazette Team Leader", SUBJECT);
    private static final StubNotify NOTIFY = new StubNotify();
    private static final ObjectMapper JSON = new ObjectMapper();

    static {
        NOTIFY.start();
    }

    @AfterAll
    static void stopNotify() {
        NOTIFY.stop();
    }

    @DynamicPropertySource
    static void notifyProperties(DynamicPropertyRegistry registry) {
        registry.add("notify.api-url", NOTIFY::baseUrl);
        registry.add("notify.api-key", NOTIFY::apiKey);
    }

    @Autowired
    private GazetteResendDelivery delivery;
    @Autowired
    private GazetteResends resends;
    @Autowired
    private GazetteRecovery recovery;
    @Autowired
    private JdbcTemplate jdbc;

    private final List<String> fixtureCases = new ArrayList<>();
    private Map<String, Object> oldSettings;

    @BeforeEach
    void configure() {
        NOTIFY.stubDefaults();
        accepted();
        oldSettings = jdbc.queryForMap("SELECT * FROM deedpoll_gazette_settings WHERE id = 1");
        jdbc.update("""
            UPDATE deedpoll_gazette_settings SET recipient_email = 'gazette@example.com', revision = 1,
                updated_at = now(), updated_by_id = 'fixture', updated_by_name = 'Fixture' WHERE id = 1
            """);
    }

    @AfterEach
    void clean() {
        jdbc.update("DELETE FROM deedpoll_gazette_resend WHERE submitted_by_id = ?", SUBJECT);
        for (String id : fixtureCases) {
            jdbc.update("DELETE FROM deedpoll_gazette_reservation WHERE deed_poll_id = ?", id);
            jdbc.update("DELETE FROM deedpoll_gazette_notice_batch_case WHERE deed_poll_id = ?", id);
            jdbc.update("DELETE FROM deedpoll_gazette_request_case WHERE deed_poll_id = ?", id);
            jdbc.update("DELETE FROM deedpoll_notes WHERE \"deedPollId\" = ?", id);
        }
        jdbc.update("DELETE FROM deedpoll_gazette_request_file_content WHERE batch_id IN "
            + "(SELECT id FROM deedpoll_gazette_request WHERE submitted_by_id = ?)", SUBJECT);
        jdbc.update("DELETE FROM deedpoll_gazette_request_file WHERE batch_id IN "
            + "(SELECT id FROM deedpoll_gazette_request WHERE submitted_by_id = ?)", SUBJECT);
        jdbc.update("DELETE FROM deedpoll_gazette_request WHERE submitted_by_id = ?", SUBJECT);
        jdbc.update("DELETE FROM deedpoll_gazette_notice_batch WHERE sent_by_id = ?", SUBJECT);
        for (String id : fixtureCases) {
            jdbc.update("DELETE FROM deedpoll_deedpoll WHERE id = ?", id);
        }
        fixtureCases.clear();
        jdbc.update("""
            UPDATE deedpoll_gazette_settings SET recipient_email = ?, revision = ?, updated_at = ?,
                updated_by_id = ?, updated_by_name = ? WHERE id = 1
            """, oldSettings.get("recipient_email"), oldSettings.get("revision"), oldSettings.get("updated_at"),
            oldSettings.get("updated_by_id"), oldSettings.get("updated_by_name"));
    }

    @ParameterizedTest
    @ValueSource(strings = {"1,0", "0,2", "1,3"})
    void threeSheetResendCarriesTheStoredBytesUnderTheThreeSheetTemplate(String spec) throws Exception {
        String[] parts = spec.split(",");
        int adults = Integer.parseInt(parts[0]);
        int minors = Integer.parseInt(parts[1]);
        UUID batch = sentBatch(adults, minors);
        final Map<String, Object> before = batchEvidence(batch);
        final UUID id = delivery.submit(TEAM_LEADER, batch, UUID.randomUUID(), 1);

        JsonNode body = theOneEmail(id);
        assertThat(body.get("template_id").asText()).isEqualTo("20000000-0000-0000-0000-000000000001");
        assertThat(placeholders(body)).containsExactlyInAnyOrder("case_count", "adult_not_referred_spreadsheet",
            "adult_referred_spreadsheet", "minors_spreadsheet");
        assertThat(body.at("/personalisation/case_count").asInt()).isEqualTo(adults + minors);
        assertStoredBytes(body, batch, Map.of("adult-not-referred", adults, "adult-referred", 0, "minors", minors));
        assertSettledAsSent(id, batch, before, adults + minors);
    }

    @Test
    void fourSheetResendCarriesTheStoredBytesWithTheOldPlaceholdersUnderTheFourSheetTemplate() throws Exception {
        Map<String, Integer> kinds = new java.util.LinkedHashMap<>();
        kinds.put("adult-referred", 1);
        kinds.put("adult-not-referred", 2);
        kinds.put("minor-referred", 0);
        kinds.put("minor-not-referred", 1);
        UUID batch = sentBatch(kinds);
        final Map<String, Object> before = batchEvidence(batch);
        final UUID id = delivery.submit(TEAM_LEADER, batch, UUID.randomUUID(), 1);

        JsonNode body = theOneEmail(id);
        assertThat(body.get("template_id").asText()).isEqualTo("20000000-0000-0000-0000-000000000002");
        assertThat(placeholders(body)).containsExactlyInAnyOrder("case_count", "adult_referred_spreadsheet",
            "adult_not_referred_spreadsheet", "minor_referred_spreadsheet", "minor_not_referred_spreadsheet");
        assertThat(body.at("/personalisation/case_count").asInt()).isEqualTo(4);
        assertStoredBytes(body, batch, kinds);
        assertSettledAsSent(id, batch, before, 4);
    }

    private JsonNode theOneEmail(UUID id) throws Exception {
        assertThat(NOTIFY.emailRequests()).hasSize(1);
        JsonNode body = JSON.readTree(NOTIFY.emailRequests().getFirst().getBody());
        assertThat(body.at("/personalisation").has("password")).isFalse();
        assertThat(body.get("email_address").asText()).isEqualTo("gazette@example.com");
        assertThat(body.get("reference").asText()).isEqualTo(id.toString());
        return body;
    }

    private static List<String> placeholders(JsonNode body) {
        List<String> names = new ArrayList<>();
        body.at("/personalisation").fieldNames().forEachRemaining(names::add);
        return names;
    }

    /**
     * Each held group's link carries exactly the stored bytes (identical SHA-256); an empty group is plain text.
     */
    private void assertStoredBytes(JsonNode body, UUID batch, Map<String, Integer> kinds) {
        kinds.forEach((kind, count) -> {
            JsonNode upload = body.at("/personalisation/" + kind.replace('-', '_') + "_spreadsheet");
            if (count == 0) {
                assertThat(upload.asText()).as(kind).isEqualTo("None in this batch");
                return;
            }
            byte[] sent = Base64.getDecoder().decode(upload.get("file").asText());
            assertThat(upload.get("filename").asText()).isEqualTo("gazette-" + kind + ".xlsx");
            assertThat(sha256(sent)).as(kind).isEqualTo(jdbc.queryForObject(
                "SELECT sha256 FROM deedpoll_gazette_request_file WHERE batch_id = ? AND kind = ?",
                String.class, batch, kind));
            assertThat(sha256(sent)).as(kind).isEqualTo(jdbc.queryForObject(
                "SELECT sha256 FROM deedpoll_gazette_request_file_content WHERE batch_id = ? AND kind = ?",
                String.class, batch, kind));
        });
    }

    private void assertSettledAsSent(UUID id, UUID batch, Map<String, Object> before, int cases) {
        assertThat(state(id)).isEqualTo("Sent");
        assertThat(batchEvidence(batch)).isEqualTo(before);
        assertThat(count("SELECT count(*) FROM deedpoll_notes WHERE note = 'London Gazette publication email resent.' "
            + "AND \"deedPollId\" IN (SELECT deed_poll_id FROM deedpoll_gazette_request_case WHERE batch_id = ?)",
            batch)).isEqualTo(cases);
        assertThat(count("SELECT count(*) FROM deedpoll_audit_event WHERE action = 'GAZETTE_NOTICE_RESENT' "
            + "AND detail ->> 'batchId' = ?", batch.toString())).isEqualTo(cases);
    }

    @ParameterizedTest
    @ValueSource(ints = {400, 403, 429})
    void provenRefusalIsNotSent(int status) {
        NOTIFY.stubSendStatus(status);
        UUID batch = sentBatch(1, 0);
        UUID id = delivery.submit(TEAM_LEADER, batch, UUID.randomUUID(), 1);
        assertThat(state(id)).isEqualTo("NotSent");
        assertThat(failure(id)).isEqualTo("PROVIDER_REFUSED");
        assertThat(count("SELECT count(*) FROM deedpoll_notes WHERE note = "
            + "'London Gazette publication request was not sent.' AND \"deedPollId\" IN "
            + "(SELECT deed_poll_id FROM deedpoll_gazette_request_case WHERE batch_id = ?)", batch)).isEqualTo(1);
        assertThat(state(batch)).isEqualTo("Sent");
    }

    @Test
    void unknownOutcomeIsUncertainAndNeverRetried() {
        NOTIFY.stubSendStatus(500);
        UUID batch = sentBatch(1, 1);
        UUID key = UUID.randomUUID();
        UUID id = delivery.submit(TEAM_LEADER, batch, key, 1);
        assertThat(state(id)).isEqualTo("Uncertain");
        assertThat(failure(id)).isEqualTo("SEND_OUTCOME_UNKNOWN");
        recovery.recover();
        assertThat(delivery.submit(TEAM_LEADER, batch, key, 1)).isEqualTo(id);
        assertThat(NOTIFY.emailRequests()).hasSize(1);
        assertThat(state(batch)).isEqualTo("Sent");
    }

    @Test
    void repeatedKeyDeliversNothingFurther() {
        UUID batch = sentBatch(1, 0);
        UUID key = UUID.randomUUID();
        UUID id = delivery.submit(TEAM_LEADER, batch, key, 1);
        assertThat(delivery.submit(TEAM_LEADER, batch, key, 1)).isEqualTo(id);
        assertThat(NOTIFY.emailRequests()).hasSize(1);
    }

    @Test
    void expiredLeaseSettlesAsTheOriginalDoes() {
        final UUID preparing = resends.admit(TEAM_LEADER, sentBatch(1, 0), UUID.randomUUID(), 1).resend().id();
        var claim = resends.admit(TEAM_LEADER, sentBatch(1, 1), UUID.randomUUID(), 1).claim();
        resends.startSend(claim);
        UUID sending = resends.admit(TEAM_LEADER, sentBatch(0, 1), UUID.randomUUID(), 1).resend().id();
        jdbc.update("UPDATE deedpoll_gazette_resend SET state = 'Sending', send_started_at = now() WHERE id = ?",
            sending);
        jdbc.update("UPDATE deedpoll_gazette_resend SET submitted_at = now() - interval '1 hour', "
            + "lease_until = now() - interval '1 minute' WHERE submitted_by_id = ?", SUBJECT);
        recovery.recover();
        assertThat(state(preparing)).isEqualTo("NotSent");
        assertThat(failure(preparing)).isEqualTo("PRE_SEND_EXPIRED");
        assertThat(state(sending)).isEqualTo("Uncertain");
        assertThat(state(claim.resendId())).isEqualTo("Uncertain");
        assertThat(NOTIFY.emailRequests()).isEmpty();
    }

    @Test
    void settlingSentTwiceWritesNotesAndAuditOnce() {
        UUID batch = sentBatch(1, 1);
        var claim = resends.admit(TEAM_LEADER, batch, UUID.randomUUID(), 1).claim();
        assertThat(resends.startSend(claim)).isTrue();
        UUID provider = UUID.randomUUID();
        assertThat(resends.sent(claim, provider, 7)).isTrue();
        assertThat(resends.sent(claim, provider, 7)).isTrue();
        assertThat(count("SELECT count(*) FROM deedpoll_notes WHERE note = 'London Gazette publication email resent.' "
            + "AND \"deedPollId\" IN (SELECT deed_poll_id FROM deedpoll_gazette_request_case WHERE batch_id = ?)",
            batch)).isEqualTo(2);
        assertThat(count("SELECT count(*) FROM deedpoll_audit_event WHERE action = 'GAZETTE_NOTICE_RESENT' "
            + "AND detail ->> 'batchId' = ?", batch.toString())).isEqualTo(2);
    }

    @Test
    void storedFilesThatHaveExpiredFailPreparationAndSendNothing() {
        UUID batch = sentBatch(1, 0);
        var claim = resends.admit(TEAM_LEADER, batch, UUID.randomUUID(), 1).claim();
        jdbc.update("UPDATE deedpoll_gazette_request_file_content SET expires_at = now() - interval '1 second' "
            + "WHERE batch_id = ?", batch);
        assertThat(resends.preparationFailed(claim)).isTrue();
        assertThat(state(claim.resendId())).isEqualTo("NotSent");
        assertThat(NOTIFY.emailRequests()).isEmpty();
    }

    private String state(UUID id) {
        return jdbc.queryForObject("SELECT state FROM deedpoll_gazette_resend WHERE id = ? UNION ALL "
            + "SELECT state FROM deedpoll_gazette_request WHERE id = ?", String.class, id, id);
    }

    private String failure(UUID id) {
        return jdbc.queryForObject("SELECT failure_code FROM deedpoll_gazette_resend WHERE id = ?", String.class, id);
    }

    private int count(String sql, Object... args) {
        return jdbc.queryForObject(sql, Integer.class, args);
    }

    private static void accepted() {
        NOTIFY.server().stubFor(post(urlPathEqualTo("/v2/notifications/email"))
            .willReturn(aResponse().withStatus(201).withHeader("Content-Type", "application/json").withBody("""
                {"id":"%s", "reference":"{{jsonPath request.body '$.reference'}}",
                 "template":{"id":"{{jsonPath request.body '$.template_id'}}", "version":7, "uri":"/template"},
                 "content":{"subject":"Gazette", "body":"Synthetic", "from_email":"court@example.com"}}
                """.formatted(StubNotify.NOTIFICATION_ID)).withTransformers("response-template")));
    }

    private Map<String, Object> batchEvidence(UUID batch) {
        return Map.of(
            "request", jdbc.queryForList("SELECT * FROM deedpoll_gazette_request WHERE id = ?", batch),
            "history", jdbc.queryForList("SELECT * FROM deedpoll_gazette_notice_batch WHERE id = ?", batch),
            "reservations",
            jdbc.queryForList("SELECT * FROM deedpoll_gazette_reservation WHERE sent_batch_id = ?", batch),
            "files", jdbc.queryForList("SELECT batch_id, kind, sha256, expires_at "
                + "FROM deedpoll_gazette_request_file_content WHERE batch_id = ?",
                batch),
            "dates", jdbc.queryForList("SELECT id, \"dateNoticeSentToLondonGazette\", \"modifiedOn\" "
                + "FROM deedpoll_deedpoll WHERE id IN (SELECT deed_poll_id FROM deedpoll_gazette_request_case "
                + "WHERE batch_id = ?) ORDER BY id", batch));
    }

    /**
     * A new-style (three-sheet) batch: adults not referred and minors.
     */
    private UUID sentBatch(int adults, int minors) {
        Map<String, Integer> kinds = new java.util.LinkedHashMap<>();
        kinds.put("adult-not-referred", adults);
        kinds.put("minors", minors);
        return sentBatch(kinds);
    }

    /**
     * A Sent batch whose stored files are exactly {@code kinds} (an empty count stores no file).
     */
    private UUID sentBatch(Map<String, Integer> kinds) {
        int adults = kinds.entrySet().stream().filter(kind -> kind.getKey().startsWith("adult"))
            .mapToInt(Map.Entry::getValue).sum();
        int minors = kinds.values().stream().mapToInt(Integer::intValue).sum() - adults;
        UUID batch = UUID.randomUUID();
        jdbc.update("""
            INSERT INTO deedpoll_gazette_request (id, request_id, payload_hash, selection_fingerprint,
                submitted_by_id, submitted_by_name, submitted_at, recipient_email, recipient_revision, adult_count,
                minor_count, template_id, reply_to_id, retention_weeks, confirm_email, owner, lease_until, state,
                send_started_at, settled_at, provider_notification_id, template_version)
            VALUES (?, ?, repeat('a', 64), 'f', ?, 'Sender', now() - interval '2 days', 'old@example.com', 1, ?, ?,
                ?, ?, 4, true, ?, now() - interval '2 days' + interval '5 minutes', 'Sent',
                now() - interval '2 days', now() - interval '2 days', ?, 1)
            """, batch, UUID.randomUUID(), SUBJECT, adults, minors, UUID.randomUUID(), UUID.randomUUID(),
            UUID.randomUUID(), UUID.randomUUID());
        jdbc.update("INSERT INTO deedpoll_gazette_notice_batch "
            + "VALUES (?, now() - interval '2 days', ?, 'Sender', ?, ?)",
            batch, SUBJECT, UUID.randomUUID(), adults + minors);
        kinds.forEach((kind, count) -> addKind(batch, kind, count));
        return batch;
    }

    private void addKind(UUID batch, String kind, int count) {
        if (count == 0) {
            return;
        }
        for (int index = 0; index < count; index++) {
            String id = UUID.randomUUID().toString();
            fixtureCases.add(id);
            jdbc.update("""
                INSERT INTO deedpoll_deedpoll (id, "modifiedOn", type, state, "dateEnroled", "displayReference",
                    "dateNoticeSentToLondonGazette")
                VALUES (?, now(), ?::"DeedPollType", 'Enroled', '2026-01-01', ?, now() - interval '2 days')
                """, id, kind.startsWith("adult") ? "Adult" : "Minor", "reference-" + id);
            jdbc.update("INSERT INTO deedpoll_gazette_request_case VALUES (?, ?, ?, ?)",
                batch, id, "reference-" + id, kind);
            jdbc.update("INSERT INTO deedpoll_gazette_notice_batch_case VALUES (?, ?, ?)",
                batch, id, "reference-" + id);
            jdbc.update("INSERT INTO deedpoll_gazette_reservation (deed_poll_id, sent_batch_id) VALUES (?, ?)",
                id, batch);
        }
        byte[] bytes = ("workbook-" + batch + "-" + kind).getBytes(StandardCharsets.UTF_8);
        String hash = sha256(bytes);
        jdbc.update("INSERT INTO deedpoll_gazette_request_file VALUES (?, ?, ?, ?, ?, ?)",
            batch, kind, "gazette-" + kind + ".xlsx", count, bytes.length, hash);
        jdbc.update("INSERT INTO deedpoll_gazette_request_file_content "
            + "VALUES (?, ?, ?, ?, now() + interval '88 days')", batch, kind, bytes, hash);
    }

    private static String sha256(byte[] bytes) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (java.security.NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        }
    }
}
