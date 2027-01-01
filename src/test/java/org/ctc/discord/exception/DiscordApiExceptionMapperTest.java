package org.ctc.discord.exception;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.io.IOException;
import java.net.SocketTimeoutException;
import org.ctc.discord.exception.DiscordApiException.Category;
import org.ctc.domain.exception.GraphicRenderException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.http.HttpStatusCode;
import org.springframework.web.client.RestClientResponseException;

class DiscordApiExceptionMapperTest {

	@Test
	void givenStatus401_whenFrom_thenReturnsDiscordAuthException() {
		// given
		var rcre = mockRcre(401, "{}");

		// when
		DiscordApiException actual = DiscordApiExceptionMapper.from(rcre);

		// then
		assertThat(actual).isInstanceOf(DiscordAuthException.class);
		assertThat(actual.category()).isEqualTo(Category.AUTH);
		assertThat(actual.getMessage()).isEqualTo(DiscordApiExceptionMapper.AUTH_MESSAGE);
	}

	@Test
	void givenStatus403WithoutMissingPermissionsCode_whenFrom_thenReturnsDiscordAuthException() {
		// given — bare 403 (no Discord error code) means real token rejection
		var rcre = mockRcre(403, "{}");

		// when
		DiscordApiException actual = DiscordApiExceptionMapper.from(rcre);

		// then
		assertThat(actual).isInstanceOf(DiscordAuthException.class);
		assertThat(actual.category()).isEqualTo(Category.AUTH);
	}

	@Test
	void givenStatus403WithCode50013_whenFrom_thenReturnsDiscordMissingPermissionsException() {
		// given — Discord JSON error code 50013 == "Missing Permissions"
		var rcre = mockRcre(403, "{\"code\":50013,\"message\":\"Missing Permissions\"}");

		// when
		DiscordApiException actual = DiscordApiExceptionMapper.from(rcre);

		// then
		assertThat(actual).isInstanceOf(DiscordMissingPermissionsException.class);
		assertThat(actual.category()).isEqualTo(Category.MISSING_PERMISSIONS);
		assertThat(actual.getMessage()).isEqualTo(DiscordApiExceptionMapper.MISSING_PERMISSIONS_MESSAGE);
	}

	@Test
	void givenStatus403WithOtherDiscordCode_whenFrom_thenReturnsDiscordAuthException() {
		// given — any 403 with a Discord code that is NOT 50013 stays AUTH
		var rcre = mockRcre(403, "{\"code\":50001,\"message\":\"Missing Access\"}");

		// when
		DiscordApiException actual = DiscordApiExceptionMapper.from(rcre);

		// then
		assertThat(actual).isInstanceOf(DiscordAuthException.class);
		assertThat(actual.category()).isEqualTo(Category.AUTH);
	}

	@Test
	void givenStatus404_whenFrom_thenReturnsDiscordNotFoundException() {
		// given
		var rcre = mockRcre(404, "{}");

		// when
		DiscordApiException actual = DiscordApiExceptionMapper.from(rcre);

		// then
		assertThat(actual).isInstanceOf(DiscordNotFoundException.class);
		assertThat(actual.category()).isEqualTo(Category.NOT_FOUND);
		assertThat(actual.getMessage()).isEqualTo(DiscordApiExceptionMapper.NOT_FOUND_MESSAGE);
	}

	@Test
	void givenFullCategoryInTheErrorTree_whenFrom_thenReturnsDiscordCategoryFullException() {
		// given
		var rcre = mockRcre(400, "{\"message\":\"Invalid Form Body\",\"code\":50035,\"errors\":{\"parent_id\":{\"_errors\":[{\"code\":\"CHANNEL_PARENT_MAX_CHANNELS\",\"message\":\"Maximum number of channels in category reached (50)\"}]}}}");

		// when
		DiscordApiException actual = DiscordApiExceptionMapper.from(rcre);

		// then
		assertThat(actual).isInstanceOf(DiscordCategoryFullException.class);
		assertThat(actual.category()).isEqualTo(Category.CATEGORY_FULL);
		assertThat(actual.getMessage()).isEqualTo(DiscordApiExceptionMapper.CATEGORY_FULL_MESSAGE);
	}

	@Test
	void givenOtherInvalidField_whenFrom_thenReturnsAConfirmedRejection() {
		// given
		var rcre = mockRcre(400, "{\"message\":\"Invalid Form Body\",\"code\":50035,\"errors\":{\"name\":{\"_errors\":[{\"code\":\"BASE_TYPE_BAD_LENGTH\",\"message\":\"Must be between 1 and 100 in length.\"}]}}}");

		// when
		DiscordApiException actual = DiscordApiExceptionMapper.from(rcre);

		// then
		assertThat(actual.category()).as("another invalid field is no full category").isEqualTo(Category.TRANSIENT);
		assertThat(actual.getMessage()).isEqualTo(DiscordApiExceptionMapper.REJECTED_MESSAGE);
	}

	@Test
	void givenServerChannelLimit_whenFrom_thenDoNotAdviseAnotherCategory() {
		// given
		var rcre = mockRcre(400, "{\"message\":\"Maximum number of guild channels reached (500)\",\"code\":30013}");

		// when
		DiscordApiException actual = DiscordApiExceptionMapper.from(rcre);

		// then
		assertThat(actual.category()).as("a new category does not help a full server").isEqualTo(Category.TRANSIENT);
		assertThat(actual.isConfirmedRejection()).isTrue();
		assertThat(actual.getMessage()).isEqualTo(DiscordApiExceptionMapper.SERVER_FULL_MESSAGE).contains("500 channels");
	}

	@Test
	void givenStatus400WithOtherCode_whenFrom_thenReturnsDiscordTransientException() {
		// given — any other 400 body falls back to TRANSIENT
		var rcre = mockRcre(400, "{\"code\":50001,\"message\":\"Missing Access\"}");

		// when
		DiscordApiException actual = DiscordApiExceptionMapper.from(rcre);

		// then
		assertThat(actual).isInstanceOf(DiscordTransientException.class);
		assertThat(actual.category()).isEqualTo(Category.TRANSIENT);
	}

	@ParameterizedTest
	@CsvSource({"400,true", "409,true", "413,true", "429,true", "408,false", "500,false", "502,false"})
	void givenStatus_whenFrom_thenOnlyAClientErrorIsAConfirmedRejection(int status, boolean confirmed) {
		// when
		DiscordApiException actual = DiscordApiExceptionMapper.from(mockRcre(status, "{}"));

		// then
		assertThat(actual.isConfirmedRejection()).as("HTTP %d", status).isEqualTo(confirmed);
		assertThat(actual.getMessage()).as("message for HTTP %d", status)
				.isEqualTo(confirmed && status != 429 ? DiscordApiExceptionMapper.REJECTED_MESSAGE : DiscordApiExceptionMapper.TRANSIENT_MESSAGE);
	}

	@ParameterizedTest
	@CsvSource({"Unknown Message,10008,true", "Unknown Webhook,10015,false", "Unknown Channel,10003,false"})
	void givenNotFoundBody_whenFrom_thenOnlyAnUnknownMessageIsMarked(String text, int code, boolean unknownMessage) {
		// when
		var actual = (DiscordNotFoundException) DiscordApiExceptionMapper.from(
				mockRcre(404, "{\"message\":\"" + text + "\",\"code\":" + code + "}"));

		// then
		assertThat(actual.isUnknownMessage()).as(text).isEqualTo(unknownMessage);
	}

	@ParameterizedTest
	@CsvSource({"Unknown Member,10007,true", "Unknown User,10013,true", "Unknown Role,10011,false", "Unknown Message,10008,false"})
	void givenNotFoundBody_whenFrom_thenOnlyAnUnknownMemberIsMarked(String text, int code, boolean unknownMember) {
		// when
		var actual = (DiscordNotFoundException) DiscordApiExceptionMapper.from(
				mockRcre(404, "{\"message\":\"" + text + "\",\"code\":" + code + "}"));

		// then
		assertThat(actual.isUnknownMember()).as(text).isEqualTo(unknownMember);
	}

	@Test
	void givenStatus500_whenFrom_thenReturnsDiscordTransientException() {
		// given
		var rcre = mockRcre(500, "");

		// when
		DiscordApiException actual = DiscordApiExceptionMapper.from(rcre);

		// then
		assertThat(actual).isInstanceOf(DiscordTransientException.class);
		assertThat(actual.category()).isEqualTo(Category.TRANSIENT);
		assertThat(actual.getMessage()).isEqualTo(DiscordApiExceptionMapper.TRANSIENT_MESSAGE);
	}

	@Test
	void givenGraphicThatWasNotDrawn_whenFrom_thenDiscordIsNotBlamed() {
		// given
		var notDrawn = new GraphicRenderException("The browser could not draw the graphic. Try again.", null);

		// when
		DiscordApiException actual = DiscordApiExceptionMapper.from(notDrawn);

		// then
		assertThat(actual.category()).isEqualTo(Category.TRANSIENT);
		assertThat(actual).hasMessage("The browser could not draw the graphic. Try again.").hasCause(notDrawn);
	}

	@Test
	void givenGenericIOException_whenFrom_thenReturnsDiscordTransientException() {
		// given — bare network/socket failures are transient by definition
		IOException e = new SocketTimeoutException("connection reset by peer");

		// when
		DiscordApiException actual = DiscordApiExceptionMapper.from(e);

		// then
		assertThat(actual).isInstanceOf(DiscordTransientException.class);
		assertThat(actual.category()).isEqualTo(Category.TRANSIENT);
		assertThat(actual.getCause()).isSameAs(e);
	}

	@Test
	void givenAlreadyMappedException_whenFrom_thenReturnsSameInstance() {
		// given — Mapper must be idempotent: already-typed exception passes through
		DiscordApiException original = new DiscordNotFoundException("already mapped", null);

		// when
		DiscordApiException actual = DiscordApiExceptionMapper.from((IOException) original);

		// then
		assertThat(actual).isSameAs(original);
	}

	@Test
	void givenAllPermits_whenSwitchOnCategory_thenExhaustive() {
		// given — sealed-permits sanity: each permit reports its matching Category
		DiscordApiException transient_ = new DiscordTransientException("t", null);
		DiscordApiException auth = new DiscordAuthException("a", null);
		DiscordApiException missingPermissions = new DiscordMissingPermissionsException("mp", null);
		DiscordApiException notFound = new DiscordNotFoundException("nf", null);
		DiscordApiException categoryFull = new DiscordCategoryFullException("cf", null);

		// when / then
		assertThat(transient_.category()).isEqualTo(Category.TRANSIENT);
		assertThat(auth.category()).isEqualTo(Category.AUTH);
		assertThat(missingPermissions.category()).isEqualTo(Category.MISSING_PERMISSIONS);
		assertThat(notFound.category()).isEqualTo(Category.NOT_FOUND);
		assertThat(categoryFull.category()).isEqualTo(Category.CATEGORY_FULL);
	}

	@Test
	void givenStatus403WithCode50001_whenFrom_thenTheMissingAccessIsKnown() {
		// when
		var missingAccess = (DiscordAuthException) DiscordApiExceptionMapper.from(mockRcre(403, "{\"message\": \"Missing Access\", \"code\": 50001}"));
		var otherAnswer = (DiscordAuthException) DiscordApiExceptionMapper.from(mockRcre(403, "{}"));

		// then
		assertThat(missingAccess.isMissingAccess()).isTrue();
		assertThat(otherAnswer.isMissingAccess()).isFalse();
	}

	@Test
	void givenStatus400WithCode30007_whenFrom_thenTheWebhookLimitIsNamed() {
		// when
		var actual = DiscordApiExceptionMapper.from(mockRcre(400, "{\"message\": \"Maximum number of webhooks reached (15)\", \"code\": 30007}"));

		// then
		assertThat(actual).hasMessage(DiscordApiExceptionMapper.WEBHOOK_LIMIT_MESSAGE);
		assertThat(actual.isConfirmedRejection()).isTrue();
	}

	private RestClientResponseException mockRcre(int statusCode, String body) {
		var rcre = mock(RestClientResponseException.class);
		when(rcre.getStatusCode()).thenReturn(HttpStatusCode.valueOf(statusCode));
		when(rcre.getResponseBodyAsString()).thenReturn(body);
		return rcre;
	}
}
