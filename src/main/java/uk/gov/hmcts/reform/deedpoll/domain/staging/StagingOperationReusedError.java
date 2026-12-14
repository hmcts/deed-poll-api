package uk.gov.hmcts.reform.deedpoll.domain.staging;

import uk.gov.hmcts.reform.deedpoll.domain.ConflictError;

/**
 * An admission whose operation id already names a different file for this owner. Still a {@link ConflictError}, so a
 * record owner's caller answers it as it always did; a citizen adapter answers {@code OPERATION_REUSED}.
 */
public class StagingOperationReusedError extends ConflictError {

    private static final long serialVersionUID = 1L;

    public StagingOperationReusedError() {
        super("The stage cannot be changed or promoted; retained evidence must be reviewed");
    }
}
