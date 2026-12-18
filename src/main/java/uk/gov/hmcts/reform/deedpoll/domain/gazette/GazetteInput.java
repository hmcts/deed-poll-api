package uk.gov.hmcts.reform.deedpoll.domain.gazette;

import uk.gov.hmcts.reform.deedpoll.entity.DeedPoll;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Set;

/**
 * Immutable mapped inputs, held only in the originating operation's memory, never persisted or returned by HTTP.
 * The workbooks built from them are kept (ADR-0013): {@code deedpoll_gazette_request_file_content} holds their bytes
 * for {@code deedpoll.gazette.file-retention-days} so a Sent batch can be resent, but these inputs are not.
 */
public record GazetteInput(String caseId, String referenceNumber, String kind, boolean referred,
                           LocalDateTime dateEnroled, String state, boolean publish,
                           LocalDateTime noticeSent, List<Object> values) {
    public GazetteInput {
        if (!("adult".equals(kind) || "minor".equals(kind)) || values == null
            || values.size() != GazetteColumn.columns(kind.equals("adult")).size()
            || values.stream().anyMatch(value -> value != null && !(value instanceof String)
                && !(value instanceof LocalDateTime))) {
            throw new IllegalArgumentException("Invalid Gazette mapped input");
        }
        values = Collections.unmodifiableList(new ArrayList<>(values));
    }

    /** The input of a case, with whether a judge directed it without rejecting (the repository's answer, frozen). */
    static GazetteInput from(DeedPoll row, boolean referred) {
        String group = switch (row.getType()) {
            case Adult, AdultTransgender -> "adult";
            case Minor, MinorTransgender -> "minor";
            default -> throw new IllegalArgumentException("Unsupported Gazette input type");
        };
        // Blank, never dropped: the layout and the template are the Gazette's, and the values freeze at admission.
        Set<GazetteColumn> withheld = GazettePublicationRule.withheld(row.getType(), row.isGazetteCustomised(),
            row.getGazetteDetails() == null ? List.of() : List.of(row.getGazetteDetails()));
        return new GazetteInput(row.getId(), row.getDisplayReference(), group, referred,
            row.getDateEnroled(),
            row.getState() == null ? null : row.getState().name(), row.isPublishToLondonGazette(),
            row.getDateNoticeSentToLondonGazette(),
            GazetteColumn.columns(group.equals("adult")).stream()
                .map(column -> withheld.contains(column) ? null : column.value(row)).toList());
    }

    /** The spreadsheet this case goes in: always a three-sheet group, so every minor is in the one Minor sheet. */
    public GazetteGroup group() {
        return GazetteGroup.forNewBatch("adult".equals(kind), referred);
    }

    @Override
    public String toString() {
        return "GazetteInput[redacted]";
    }
}
