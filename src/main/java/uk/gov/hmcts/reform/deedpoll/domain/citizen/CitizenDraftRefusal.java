package uk.gov.hmcts.reform.deedpoll.domain.citizen;

/** Why a draft write was refused with a 409: the code a client branches on. */
public enum CitizenDraftRefusal {
    /** The citizen already holds the most drafts a citizen may. */
    TOO_MANY_DRAFTS,
    /** The save was made against a revision that is no longer the draft's. */
    STALE_REVISION,
    /** The payment presented for a submit already paid for another application. */
    PAYMENT_ALREADY_USED,
    /** The draft has a payment that is paid or not known to have ended unpaid, so it cannot be deleted. */
    HOLDS_PAYMENT
}
