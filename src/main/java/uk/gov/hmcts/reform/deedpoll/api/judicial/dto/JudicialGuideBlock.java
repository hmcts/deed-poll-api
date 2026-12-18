package uk.gov.hmcts.reform.deedpoll.api.judicial.dto;

import com.fasterxml.jackson.annotation.JsonInclude;
import io.swagger.v3.oas.annotations.media.Schema;
import uk.gov.hmcts.reform.deedpoll.domain.guidance.GuideBlock;

import java.util.List;
import java.util.UUID;

/**
 * One block of a guide, as a Master reads it (plan 20261218-guidance-editing, decision 2). Only the keys its kind
 * has are present: {@code text} on a heading, paragraph or callout, {@code variant} on a callout, {@code items}
 * on a list or steps, and {@code caption} (when it has one), {@code head} and {@code rows} on a table.
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record JudicialGuideBlock(
    @Schema(description = "The block's server-assigned id, kept through every draft and version.") UUID id,
    @Schema(allowableValues = {"heading", "paragraph", "callout", "list", "steps", "table"}) String kind,
    @Schema(description = "aat-only on a block admin shows only in its AAT-only environments; absent otherwise. api "
        + "never filters on it.", allowableValues = {GuideBlock.AAT_ONLY}, nullable = true) String availability,
    @Schema(description = "A callout's style.", allowableValues = {"inset", "warning"}, nullable = true)
    String variant,
    @Schema(nullable = true) String text,
    @Schema(nullable = true) List<String> items,
    @Schema(nullable = true) String caption,
    @Schema(nullable = true) List<String> head,
    @Schema(description = "Every row has as many cells as head.", nullable = true) List<List<String>> rows) {

    public static JudicialGuideBlock from(GuideBlock block) {
        String availability = block.aatOnly() ? GuideBlock.AAT_ONLY : null;
        return switch (block) {
            case GuideBlock.Heading heading -> text(heading, availability, null, heading.text());
            case GuideBlock.Paragraph paragraph -> text(paragraph, availability, null, paragraph.text());
            case GuideBlock.Callout callout ->
                text(callout, availability, callout.variant().wire(), callout.text());
            case GuideBlock.Bullets bullets -> items(bullets, availability, bullets.items());
            case GuideBlock.Steps steps -> items(steps, availability, steps.items());
            case GuideBlock.Table table -> new JudicialGuideBlock(table.id(), table.kind(), availability, null, null,
                null, table.caption(), table.head(), table.rows());
        };
    }

    private static JudicialGuideBlock text(GuideBlock block, String availability, String variant, String text) {
        return new JudicialGuideBlock(block.id(), block.kind(), availability, variant, text, null, null, null, null);
    }

    private static JudicialGuideBlock items(GuideBlock block, String availability, List<String> items) {
        return new JudicialGuideBlock(block.id(), block.kind(), availability, null, null, items, null, null, null);
    }
}
