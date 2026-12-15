package uk.gov.hmcts.reform.deedpoll.domain.mi;

import com.tngtech.archunit.core.domain.JavaClasses;
import com.tngtech.archunit.core.importer.ClassFileImporter;
import com.tngtech.archunit.core.importer.ImportOption;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses;

/**
 * {@link StageTimings} has no endpoint (plan 20261214-citizen-4a, decision 1): only the citizen view model reads it,
 * so nothing under {@code api} may, and so no controller or DTO can publish its count. Imports only {@code api}.
 */
class StageTimingsBoundaryTest {

    @Test
    @DisplayName("nothing under api depends on StageTimings or its rows")
    void noRouteReadsStageTimings() {
        JavaClasses api = new ClassFileImporter().withImportOption(ImportOption.Predefined.DO_NOT_INCLUDE_TESTS)
            .importPackages("uk.gov.hmcts.reform.deedpoll.api");

        noClasses().that().resideInAPackage("uk.gov.hmcts.reform.deedpoll.api..")
            .should().dependOnClassesThat().haveFullyQualifiedName(StageTimings.class.getName())
            .orShould().dependOnClassesThat().haveFullyQualifiedName(
                "uk.gov.hmcts.reform.deedpoll.repository.ManagementInformationRepository$StageTimingRow")
            .orShould().dependOnClassesThat().haveFullyQualifiedName(CitizenTimingProperties.class.getName())
            .check(api);
    }
}
