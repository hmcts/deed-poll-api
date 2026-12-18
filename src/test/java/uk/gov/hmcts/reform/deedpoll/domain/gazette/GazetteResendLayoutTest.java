package uk.gov.hmcts.reform.deedpoll.domain.gazette;

import org.junit.jupiter.api.Test;
import org.springframework.transaction.PlatformTransactionManager;
import uk.gov.hmcts.reform.deedpoll.domain.audit.AuditTrail;
import uk.gov.hmcts.reform.deedpoll.domain.auth.CurrentUser;
import uk.gov.hmcts.reform.deedpoll.domain.auth.Role;
import uk.gov.hmcts.reform.deedpoll.domain.notes.NoteService;
import uk.gov.hmcts.reform.deedpoll.notify.NotifyProperties;
import uk.gov.hmcts.reform.deedpoll.repository.GazetteRequestRepository;
import uk.gov.hmcts.reform.deedpoll.repository.GazetteResendRepository;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * Which template a resend admission takes, and when it refuses before reading any configuration. No database: the
 * stored kinds are the only input that matters here, and the order of the checks is what is pinned.
 */
class GazetteResendLayoutTest {
    private static final CurrentUser TEAM_LEADER =
        CurrentUser.currentUser(List.of(Role.TEAM_LEADER), "Gazette Team Leader", "gazette-layout-test");
    private static final String THREE_SHEET_TEMPLATE = "20000000-0000-0000-0000-000000000001";

    private final GazetteRequestRepository requests = mock(GazetteRequestRepository.class);
    private final GazetteResendRepository resends = mock(GazetteResendRepository.class);

    @Test
    void legacyAndMixedKindsAreRefusedBeforeConfigurationIsRead() {
        for (Map<String, Integer> kinds : List.of(Map.of("adult", 1, "minor", 1), Map.of("minor", 2),
            Map.of("minors", 1, "minor-not-referred", 1), Map.of("adult-referred", 1, "adult", 1),
            Map.of("unknown", 1), Map.<String, Integer>of())) {
            UUID batch = sentBatch(kinds);
            GazetteConfiguration configuration = mock(GazetteConfiguration.class);
            assertThatThrownBy(() -> admission(configuration).admit(TEAM_LEADER, batch, UUID.randomUUID(), 1))
                .as(kinds.toString()).isInstanceOfSatisfying(GazetteRefusal.class,
                    refusal -> assertThat(refusal.code()).isEqualTo(GazetteRefusal.Code.FILES_UNAVAILABLE));
            verifyNoInteractions(configuration);
        }
        verify(resends, never()).insert(any());
    }

    @Test
    void anUnsetFourSheetTemplateRefusesOnlyAFourSheetResend() {
        GazetteConfiguration threeSheetOnly = new GazetteConfiguration(new NotifyProperties("https://notify.invalid",
            "synthetic", Map.of("gazette", THREE_SHEET_TEMPLATE), "10000000-0000-0000-0000-000000000001", 4), true);
        assertThat(threeSheetOnly.forBatch().templateId()).isEqualTo(UUID.fromString(THREE_SHEET_TEMPLATE));
        UUID batch = sentBatch(Map.of("adult-referred", 1, "minor-not-referred", 1));
        assertThatThrownBy(() -> admission(threeSheetOnly).admit(TEAM_LEADER, batch, UUID.randomUUID(), 1))
            .isInstanceOfSatisfying(GazetteRefusal.class,
                refusal -> assertThat(refusal.code()).isEqualTo(GazetteRefusal.Code.GAZETTE_UNAVAILABLE));
        verify(resends, never()).insert(any());
    }

    @Test
    void theStoredKindsChooseTheLayoutAskedFor() {
        for (var expected : Map.of(
            GazetteLayout.THREE_SHEETS, Map.of("adult-not-referred", 1, "minors", 1),
            GazetteLayout.FOUR_SHEETS, Map.of("adult-referred", 1, "minor-referred", 1)).entrySet()) {
            UUID batch = sentBatch(expected.getValue());
            GazetteConfiguration configuration = mock(GazetteConfiguration.class);
            when(configuration.forLayout(any())).thenThrow(new GazetteRefusal(GazetteRefusal.Code.GAZETTE_UNAVAILABLE));
            assertThatThrownBy(() -> admission(configuration).admit(TEAM_LEADER, batch, UUID.randomUUID(), 1))
                .isInstanceOf(GazetteRefusal.class);
            verify(configuration).forLayout(expected.getKey());
            verify(configuration, never()).forBatch();
        }
    }

    private GazetteResends admission(GazetteConfiguration configuration) {
        return new GazetteResends(requests, resends, configuration, mock(PlatformTransactionManager.class),
            mock(NoteService.class), mock(AuditTrail.class));
    }

    private UUID sentBatch(Map<String, Integer> kinds) {
        UUID batch = UUID.randomUUID();
        LocalDateTime then = LocalDateTime.now().minusDays(2);
        when(requests.read(batch, true)).thenReturn(Optional.of(new GazetteRequest(batch, UUID.randomUUID(),
            "a".repeat(64), "sender", "Sender", then, "old@example.com", 1, 1, 1,
            new GazetteDeliveryConfiguration(UUID.randomUUID(), UUID.randomUUID(), 4), UUID.randomUUID(),
            then.plusMinutes(5), GazetteRequestState.Sent, then, UUID.randomUUID(), 1)));
        when(requests.groupCounts(batch)).thenReturn(kinds);
        return batch;
    }
}
