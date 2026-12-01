package uk.gov.hmcts.reform.deedpoll.domain.deedpoll;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * Where this service's reference serials start in each year: {@code deedpoll.cases.reference-serial-floor}
 * ({@code REFERENCE_SERIAL_FLOOR}).
 *
 * <p>The Power App allocates KBDP/KBDR serials from 00001 each year, and most of its cases are still to be migrated
 * with their references unchanged. This service's serials therefore take a range of their own above the floor
 * (Steve, 2026-12-01: 50001, more than three times the Power App's busiest year), so a reference allocated here
 * never duplicates one still to arrive. The reference keeps its five-digit shape, so the floor must leave room below
 * {@value ReferenceNumbers#MAX_SERIAL}.
 *
 * @param referenceSerialFloor the first serial of a year and the lowest ever allocated; unset is
 *     {@value #REFERENCE_SERIAL_FLOOR}
 */
@ConfigurationProperties(prefix = "deedpoll.cases")
public record ReferenceSerialProperties(Integer referenceSerialFloor) {

    /** Steve's floor, 2026-12-01. */
    public static final int REFERENCE_SERIAL_FLOOR = 50_001;

    public ReferenceSerialProperties {
        referenceSerialFloor = referenceSerialFloor == null ? REFERENCE_SERIAL_FLOOR : referenceSerialFloor;
        if (referenceSerialFloor < 1 || referenceSerialFloor > ReferenceNumbers.MAX_SERIAL) {
            // Below 1 is no floor at all; above the five-digit shape no serial could ever be allocated.
            throw new IllegalArgumentException(
                "the reference serial floor must be between 1 and " + ReferenceNumbers.MAX_SERIAL);
        }
    }
}
