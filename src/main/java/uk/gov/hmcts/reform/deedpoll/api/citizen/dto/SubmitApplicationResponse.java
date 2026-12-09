package uk.gov.hmcts.reform.deedpoll.api.citizen.dto;

/**
 * The answer to a submit: the reference of the case the application became, which the citizen quotes if they need to
 * contact the office. Never the case id, the payment or any answer.
 *
 * @param reference the case's reference number
 */
public record SubmitApplicationResponse(String reference) {
}
