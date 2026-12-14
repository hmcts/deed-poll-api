package uk.gov.hmcts.reform.deedpoll.domain.citizen;

import uk.gov.hmcts.reform.deedpoll.domain.ConflictError;

/**
 * A refused staff retry of a citizen's evidence (plan 20261214-citizen-5a, decision 8): a 409 carrying a fixed code, so
 * the HTTP layer can publish it beside the words. Still a {@link ConflictError}. The words name no file.
 */
public class CitizenEvidenceRetryError extends ConflictError {

    private static final long serialVersionUID = 1L;

    /**
     * Why the retry was refused.
     */
    public enum Code {
        /**
         * The row is not {@code NeedsAttention}: it is waiting, being attached or attached already.
         */
        NOT_NEEDING_ATTENTION("This file is not waiting for a person: it is queued, being attached or attached "
            + "already. Reload."),
        /**
         * The row needs a person, but sending it back could send the file to CDAM again, or the stored bytes are not
         * the citizen's. Only an investigation settles it.
         */
        NEEDS_INVESTIGATION("This file cannot be retried safely: its upload to the document store may already have "
            + "reached it, was refused, or stored different bytes. Investigate it as docs/CDAM-RECOVERY.md "
            + "describes; it is kept.");

        private final String message;

        Code(String message) {
            this.message = message;
        }

        public String message() {
            return message;
        }
    }

    private final Code code;

    public CitizenEvidenceRetryError(Code code) {
        super(code.message());
        this.code = code;
    }

    public Code code() {
        return code;
    }
}
