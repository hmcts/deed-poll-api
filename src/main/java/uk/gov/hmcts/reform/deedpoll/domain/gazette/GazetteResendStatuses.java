package uk.gov.hmcts.reform.deedpoll.domain.gazette;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import uk.gov.hmcts.reform.deedpoll.domain.NotFoundError;
import uk.gov.hmcts.reform.deedpoll.domain.auth.Capability;
import uk.gov.hmcts.reform.deedpoll.domain.auth.CurrentUser;
import uk.gov.hmcts.reform.deedpoll.repository.GazetteRequestRepository;
import uk.gov.hmcts.reform.deedpoll.repository.GazetteResendRepository;
import uk.gov.hmcts.reform.deedpoll.repository.GazetteSettingsRepository;

import java.util.List;
import java.util.UUID;

/** Reads of a batch's resends (ADR-0013), behind ACCESS_GAZETTE before anything is read. */
@Service
@Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
public class GazetteResendStatuses {
    private final GazetteResendRepository resends;

    private final GazetteRequestRepository requests;
    private final GazetteSettingsRepository settings;

    public GazetteResendStatuses(GazetteResendRepository resends, GazetteRequestRepository requests,
                                 GazetteSettingsRepository settings) {
        this.resends = resends;
        this.requests = requests;
        this.settings = settings;
    }

    /** The saved recipient and revision a resend of this batch would name; read without a lock, never logged. */
    public GazetteResendRecipient recipient(CurrentUser caller, UUID batchId) {
        caller.require(Capability.ACCESS_GAZETTE);
        // As admission: a batch sent before the request ledger exists, though a resend of it is refused later.
        if (!resends.batchExists(batchId) && !requests.legacyBatch(batchId)) {
            throw new NotFoundError("Gazette batch not found");
        }
        GazetteSettings saved = settings.read(false);
        return new GazetteResendRecipient(saved.recipientEmail(), saved.revision());
    }

    public List<GazetteResendStatus> list(CurrentUser caller, UUID batchId) {
        caller.require(Capability.ACCESS_GAZETTE);
        if (!resends.batchExists(batchId)) {
            throw new NotFoundError("Gazette batch not found");
        }
        return resends.statuses(batchId, null);
    }

    public GazetteResendStatus one(CurrentUser caller, UUID batchId, UUID resendId) {
        caller.require(Capability.ACCESS_GAZETTE);
        return resends.statuses(batchId, resendId).stream().findFirst()
            .orElseThrow(() -> new NotFoundError("Gazette resend not found"));
    }
}
