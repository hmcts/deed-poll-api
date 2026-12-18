package uk.gov.hmcts.reform.deedpoll.domain.gazette;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.HexFormat;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** Which stored kinds evidence may name, and how a prepared file's name becomes its kind. */
class GazetteFileEvidenceTest {

    private static final String SHA = "a".repeat(64);

    @ParameterizedTest
    @ValueSource(strings = {"adult", "minor", "adult-referred", "adult-not-referred", "minor-referred",
        "minor-not-referred", "minors"})
    void acceptsTheLegacyKindsAndEveryGroupKey(String kind) {
        GazetteFileEvidence evidence = new GazetteFileEvidence(kind, 1, 1, SHA);
        assertThat(evidence.filename()).isEqualTo("gazette-" + kind + ".xlsx");
    }

    @ParameterizedTest
    @ValueSource(strings = {"minors-referred", "Minors", "", "adults"})
    void refusesAnyOtherKind(String kind) {
        assertThatThrownBy(() -> new GazetteFileEvidence(kind, 1, 1, SHA))
            .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void theMinorsFileIsEvidencedUnderItsOwnKindWithItsBytesDigest() throws Exception {
        byte[] bytes = "workbook".getBytes(StandardCharsets.UTF_8);
        GazetteFileEvidence evidence = GazetteFileEvidence.of(
            new GeneratedGazetteSpreadsheet("gazette-minors.xlsx", 3, bytes));
        assertThat(evidence.kind()).isEqualTo("minors");
        assertThat(evidence.caseCount()).isEqualTo(3);
        assertThat(evidence.byteSize()).isEqualTo(bytes.length);
        assertThat(evidence.sha256()).isEqualTo(
            HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes)));
    }

    @Test
    void legacyAndFourSheetFileNamesKeepTheirKinds() {
        byte[] bytes = {1};
        assertThat(GazetteFileEvidence.of(new GeneratedGazetteSpreadsheet("gazette-minor.xlsx", 1, bytes)).kind())
            .isEqualTo("minor");
        assertThat(GazetteFileEvidence.of(
            new GeneratedGazetteSpreadsheet("gazette-minor-referred.xlsx", 1, bytes)).kind())
            .isEqualTo("minor-referred");
        assertThatThrownBy(() -> GazetteFileEvidence.of(
            new GeneratedGazetteSpreadsheet("gazette-minors-referred.xlsx", 1, bytes)))
            .isInstanceOf(IllegalArgumentException.class);
    }
}
