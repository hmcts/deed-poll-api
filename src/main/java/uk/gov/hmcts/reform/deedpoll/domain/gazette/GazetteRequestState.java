package uk.gov.hmcts.reform.deedpoll.domain.gazette;

@SuppressWarnings("java:S115") // These names are stored by the dispatch ledger or outbox.
public enum GazetteRequestState {
    Preparing, Sending, Sent, NotSent, Uncertain
}
