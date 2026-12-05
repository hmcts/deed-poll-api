package uk.gov.hmcts.reform.deedpoll.domain.gazette;

import org.apache.poi.EncryptedDocumentException;
import org.apache.poi.ss.usermodel.DataFormatter;
import org.apache.poi.ss.usermodel.Sheet;
import org.apache.poi.ss.usermodel.Workbook;
import org.apache.poi.ss.usermodel.WorkbookFactory;
import org.junit.jupiter.api.Test;
import uk.gov.hmcts.reform.deedpoll.entity.DeedPoll;
import uk.gov.hmcts.reform.deedpoll.entity.enums.DeedPollType;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** The batch password and the encrypted workbook. */
class GazetteWorkbookProtectionTest {

    private final GazetteWorkbookProtection protection = new GazetteWorkbookProtection();
    private final GazetteSpreadsheet generator = new GazetteSpreadsheet();

    @Test
    void passwordHasSixteenTypeableCharactersAndDiffersEachCall() {
        Set<String> seen = new HashSet<>();
        for (int index = 0; index < 50; index++) {
            String password = protection.newPassword();
            assertThat(password).hasSize(16).matches("[ABCDEFGHJKLMNPQRSTUVWXYZabcdefghijkmnopqrstuvwxyz23456789]+");
            seen.add(password);
        }
        assertThat(seen).hasSize(50);
    }

    @Test
    void opensWithThePasswordAndHoldsTheSameCellsAsThePlainFile() throws IOException {
        GeneratedGazetteSpreadsheet plain = file(DeedPollType.Adult, 3);
        String password = protection.newPassword();
        GeneratedGazetteSpreadsheet sealed = protection.protect(plain, password);
        assertThat(sealed.filename()).isEqualTo(plain.filename());
        assertThat(sealed.caseCount()).isEqualTo(3);
        assertThat(sealed.content()).isNotEqualTo(plain.content());
        try (Workbook expected = WorkbookFactory.create(new ByteArrayInputStream(plain.content()));
             Workbook actual = WorkbookFactory.create(new ByteArrayInputStream(sealed.content()), password)) {
            assertThat(cells(actual.getSheetAt(0))).isEqualTo(cells(expected.getSheetAt(0)));
            assertThat(actual.getSheetAt(0).getRow(1).getCell(1).getCellStyle().getDataFormatString())
                .isEqualTo("dd/mm/yyyy");
        }
    }

    @Test
    void doesNotOpenWithAnotherPasswordOrNone() throws IOException {
        GeneratedGazetteSpreadsheet sealed = protection.protect(file(DeedPollType.Minor, 1), "CorrectPassword23");
        byte[] content = sealed.content();
        assertThatThrownBy(() -> WorkbookFactory.create(new ByteArrayInputStream(content), "WrongPassword234"))
            .isInstanceOf(EncryptedDocumentException.class);
        assertThatThrownBy(() -> WorkbookFactory.create(new ByteArrayInputStream(content)))
            .isInstanceOf(EncryptedDocumentException.class);
    }

    @Test
    void twoEncryptionsOfOneFileDiffer() throws IOException {
        GeneratedGazetteSpreadsheet plain = file(DeedPollType.Adult, 1);
        assertThat(protection.protect(plain, "SamePassword234").content())
            .isNotEqualTo(protection.protect(plain, "SamePassword234").content());
    }

    @Test
    void refusesAMissingPasswordWithoutEchoingAnything() throws IOException {
        GeneratedGazetteSpreadsheet plain = file(DeedPollType.Adult, 1);
        assertThatThrownBy(() -> protection.protect(plain, " ")).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> protection.protect(plain, null)).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void hundredWidestCasesStayFarBelowTheTwoMegabyteLimit() throws IOException {
        GeneratedGazetteSpreadsheet sealed =
            protection.protect(file(DeedPollType.Adult, 100), protection.newPassword());
        assertThat(sealed.content().length).isLessThan(2 * 1024 * 1024 / 4);
    }

    private GeneratedGazetteSpreadsheet file(DeedPollType type, int count) {
        List<DeedPoll> cases = new ArrayList<>();
        for (int index = 0; index < count; index++) {
            DeedPoll record = new DeedPoll();
            record.setId("case-" + index);
            record.setType(type);
            record.setDisplayReference("KBDP2026-" + index);
            record.setNewForename("N".repeat(100));
            record.setDateOfApplication(java.time.LocalDateTime.of(2026, 1, 2, 0, 0));
            cases.add(record);
        }
        return generator.generate(cases, Set.of()).getFirst();
    }

    private static List<List<String>> cells(Sheet sheet) {
        DataFormatter formatter = new DataFormatter();
        List<List<String>> rows = new ArrayList<>();
        sheet.forEach(row -> {
            List<String> values = new ArrayList<>();
            row.forEach(cell -> values.add(formatter.formatCellValue(cell)));
            rows.add(values);
        });
        return rows;
    }
}
