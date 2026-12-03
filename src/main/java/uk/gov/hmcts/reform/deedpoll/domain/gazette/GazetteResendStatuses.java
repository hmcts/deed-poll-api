package uk.gov.hmcts.reform.deedpoll.domain.gazette;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import uk.gov.hmcts.reform.deedpoll.domain.NotFoundError;
import uk.gov.hmcts.reform.deedpoll.domain.auth.Capability;
import uk.gov.hmcts.reform.deedpoll.domain.auth.CurrentUser;
import uk.gov.hmcts.reform.deedpoll.repository.GazetteResendRepository;

import java.util.List;
import java.util.UUID;

/** Reads of a batch's resends (ADR-0013), behind ACCESS_GAZETTE before anything is read. */
@Service
@Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
public class GazetteResendStatuses {
    private final GazetteResendRepository resends;

    public GazetteResendStatuses(GazetteResendRepository resends) {
        this.resends = resends;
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
