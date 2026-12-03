/**
 * The citizen HTTP surface: {@code /citizen/**}.
 *
 * <p>Every route sits behind {@code SecurityConfiguration.citizenFilterChain}, which admits a request only with a
 * verified {@code deed_poll_web} S2S token <em>and</em> the citizen's own IDAM bearer; the citizen is
 * {@code CitizenCallers.required()}, their userinfo {@code uid}, and never a {@code CurrentUser}. Draft applications
 * (plan 20261202-citizen-2a-api-drafts) are the first operations. A route added here still needs its own rate
 * limiting and OpenAPI security scheme; the chain supplies neither.
 *
 * <p>The namespace stays apart from the caseworker and judicial ones: a DTO reused across audiences is one field away
 * from exposing the first audience's data to the second. {@code NamespaceSeparationSecurityTest} asserts it.
 */
package uk.gov.hmcts.reform.deedpoll.api.citizen.controller;
