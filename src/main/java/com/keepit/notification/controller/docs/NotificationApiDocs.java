package com.keepit.notification.controller.docs;

import static com.keepit.auth.exception.AuthErrorCode.PROFILE_REQUIRED;
import static com.keepit.auth.exception.AuthErrorCode.SUSPENDED;
import static com.keepit.global.response.code.ErrorResponseCode.INVALID_HTTP_MESSAGE_BODY;
import static com.keepit.global.response.code.ErrorResponseCode.INVALID_HTTP_MESSAGE_PARAMETER;
import static com.keepit.global.response.code.ErrorResponseCode.SERVER_ERROR;
import static com.keepit.global.response.code.ErrorResponseCode.UNAUTHORIZED_REQUEST;
import static com.keepit.global.response.code.ErrorResponseCode.UNSUPPORTED_MEDIA_TYPE;
import static com.keepit.notification.exception.NotificationErrorCode.INVALID_PUSH_TOKEN;
import static com.keepit.notification.exception.NotificationErrorCode.NOTIFICATION_NOT_FOUND;
import static org.springframework.http.MediaType.APPLICATION_JSON_VALUE;

import com.keepit.global.config.SwaggerConfig;
import com.keepit.global.response.SuccessResponse;
import com.keepit.global.swagger.ApiErrorCodes;
import com.keepit.notification.dto.NotificationListResponse;
import com.keepit.notification.dto.PushDeviceRegisterRequest;
import com.keepit.notification.dto.UnreadNotificationCountResponse;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.ExampleObject;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.parameters.RequestBody;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;

/** 알림 API의 Swagger 설명을 컨트롤러 구현과 분리한다. */
public final class NotificationApiDocs {

	private NotificationApiDocs() {
	}

	@Tag(name = "Notification", description = "알림함 조회·읽음 처리, 푸시 수신 기기 등록")
	public interface PushDeviceRegistration {

		// 로그인한 회원이 SDK에서 받은 FCM 등록 토큰을 원문 그대로 보내는 방법을 설명한다.
		@Operation(summary = "푸시 수신 기기 등록 (NOTI-940)", security = @SecurityRequirement(name = SwaggerConfig.BEARER_AUTH),
				description = """
						KEEPIT 액세스 토큰으로 인증하고 앱의 FCM 등록 토큰을 보낸다. 토큰을 자르거나 대소문자를 바꾸지 않는다.
						같은 회원이 같은 토큰으로 다시 요청하면 기존 기기의 등록 시각을 갱신한다.
						다른 회원이 같은 토큰을 등록하면 기기 소유권이 바뀌고 이전 회원의 해당 기기 발송 작업은 삭제된다.
						같은 회원의 서로 다른 토큰은 별도 기기로 보관한다. 등록 시 Firebase를 호출하지 않는다.
						""",
				requestBody = @RequestBody(required = true, content = @Content(mediaType = APPLICATION_JSON_VALUE,
						schema = @Schema(implementation = PushDeviceRegisterRequest.class),
						examples = @ExampleObject(name = "REGISTER_TOKEN", value = """
								{"token":"example-fcm-token"}
								"""))))
		@ApiResponse(responseCode = "200", description = "등록 성공. success는 true, code는 SUCCESS_200, data는 null이다.",
				useReturnTypeSchema = true, content = @Content(mediaType = APPLICATION_JSON_VALUE,
						examples = @ExampleObject(name = "SUCCESS_200", value = """
								{
								  "success": true,
								  "timestamp": "2026-12-20 14:30:00",
								  "code": "SUCCESS_200",
								  "httpStatus": 200,
								  "message": "호출에 성공했습니다.",
								  "data": null
								}
								""")))
		// 각 실패 응답에 공통 ErrorResponse 스키마와 코드별 예시를 붙인다.
		@ApiErrorCodes(notification = INVALID_PUSH_TOKEN, auth = {SUSPENDED, PROFILE_REQUIRED},
				global = {INVALID_HTTP_MESSAGE_BODY, UNAUTHORIZED_REQUEST, UNSUPPORTED_MEDIA_TYPE, SERVER_ERROR},
				details = {
						@ApiErrorCodes.Detail(code = "NOTIFICATION_400_1", summary = "FCM 등록 토큰 검증 실패",
								description = "토큰 필드가 없거나 null이거나 1~2048자의 공백 없는 출력 가능 ASCII 문자열이 아니다."),
						@ApiErrorCodes.Detail(code = "GLOBAL_400_2", summary = "요청 본문 형식 오류",
								description = "JSON 객체를 읽을 수 없거나 토큰 필드의 값이 숫자 등 문자열 이외의 타입이다."),
						@ApiErrorCodes.Detail(code = "GLOBAL_401", summary = "유효한 로그인 세션 필요",
								description = "액세스 토큰이 없거나 유효하지 않거나, 해당 토큰의 로그인 세션이 종료·교체됐다."),
						@ApiErrorCodes.Detail(code = "AUTH_403_1", summary = "정지 회원",
								description = "정지된 회원은 푸시 수신 기기를 등록할 수 없다."),
						@ApiErrorCodes.Detail(code = "AUTH_403_2", summary = "프로필 등록 필요",
								description = "필수 프로필을 완성하고 일반 액세스 토큰을 발급받아 다시 요청한다."),
						@ApiErrorCodes.Detail(code = "GLOBAL_415", summary = "요청 Content-Type 오류",
								description = "요청 본문을 application/json으로 보낸다."),
						@ApiErrorCodes.Detail(code = "GLOBAL_500", summary = "서버 내부 오류",
								description = "서버 오류로 기기 등록을 완료하지 못했다.")
				})
		SuccessResponse<Void> register(@Parameter(hidden = true) Long userId,
				@Parameter(hidden = true) Long sessionId, PushDeviceRegisterRequest request);
	}

	@Tag(name = "Notification", description = "알림함 조회·읽음 처리, 푸시 수신 기기 등록")
	public interface Inbox {

		// 목록의 커서 사용법과 클라이언트가 알림 문구를 만드는 기준을 설명한다.
		@Operation(summary = "내 알림 목록 조회 (MYP-620)", security = @SecurityRequirement(name = SwaggerConfig.BEARER_AUTH),
				description = """
						KEEPIT 액세스 토큰으로 본인의 알림을 알림 ID 내림차순으로 조회한다.
						처음에는 cursor를 생략한다. 다음 페이지는 응답의 nextCursor를 보낸다.
						목록 조회는 읽음 상태를 바꾸지 않는다. 클라이언트는 알림 type으로 표시할 문구를 만든다.
						""")
		@ApiResponse(responseCode = "200", description = "알림 목록 조회 성공", useReturnTypeSchema = true,
				content = @Content(mediaType = APPLICATION_JSON_VALUE,
						examples = @ExampleObject(name = "SUCCESS_200", value = """
								{
								  "success": true,
								  "timestamp": "2026-12-23 14:30:00",
								  "code": "SUCCESS_200",
								  "httpStatus": 200,
								  "message": "호출에 성공했습니다.",
								  "data": {
								    "content": [
								      {"notificationId":42,"type":"ACCEPTED","rentalId":101,
								       "read":false,"createdAt":"2026-12-23T14:30:00"}
								    ],
								    "nextCursor": 42,
								    "hasNext": true
								  }
								}
								""")))
		@ApiErrorCodes(auth = {SUSPENDED, PROFILE_REQUIRED},
				global = {INVALID_HTTP_MESSAGE_PARAMETER, UNAUTHORIZED_REQUEST, SERVER_ERROR},
				details = @ApiErrorCodes.Detail(code = "GLOBAL_400_3", summary = "목록 파라미터 오류",
						description = "cursor는 생략하거나 1 이상의 정수로 보내고 size는 1~50의 정수로 보낸다."))
		SuccessResponse<NotificationListResponse> getMyNotifications(@Parameter(hidden = true) Long userId,
				@Parameter(description = "이전 응답의 nextCursor. 첫 페이지는 생략한다.") @Min(1) Long cursor,
				@Parameter(description = "한 페이지의 최대 항목 수. 기본 20, 범위 1~50.") @Min(1) @Max(50) int size);

		// 개수 응답은 읽음 상태를 변경하지 않고 배지에 사용할 값을 제공한다.
		@Operation(summary = "안 읽은 알림 개수 조회 (MYP-620)", security = @SecurityRequirement(name = SwaggerConfig.BEARER_AUTH),
				description = "KEEPIT 액세스 토큰으로 본인이 읽지 않은 알림 수만 조회한다.")
		@ApiResponse(responseCode = "200", description = "안 읽은 알림 개수 조회 성공", useReturnTypeSchema = true,
				content = @Content(mediaType = APPLICATION_JSON_VALUE,
						examples = @ExampleObject(name = "SUCCESS_200", value = """
								{
								  "success": true,
								  "timestamp": "2026-12-23 14:30:00",
								  "code": "SUCCESS_200",
								  "httpStatus": 200,
								  "message": "호출에 성공했습니다.",
								  "data": {"unreadCount": 3}
								}
								""")))
		@ApiErrorCodes(auth = {SUSPENDED, PROFILE_REQUIRED}, global = {UNAUTHORIZED_REQUEST, SERVER_ERROR})
		SuccessResponse<UnreadNotificationCountResponse> getUnreadCount(@Parameter(hidden = true) Long userId);

		// 읽음 처리를 반복할 수 있고, 조회할 수 없는 알림은 동일한 오류를 반환한다.
		@Operation(summary = "내 알림 읽음 처리 (MYP-620)", security = @SecurityRequirement(name = SwaggerConfig.BEARER_AUTH),
				description = "본인의 알림을 읽음 처리한다. 이미 읽은 알림을 요청해도 성공하며 안 읽은 개수는 그대로다.")
		@ApiResponse(responseCode = "200", description = "읽음 처리 성공. data는 null이다.", useReturnTypeSchema = true,
				content = @Content(mediaType = APPLICATION_JSON_VALUE,
						examples = @ExampleObject(name = "SUCCESS_200", value = """
								{
								  "success": true,
								  "timestamp": "2026-12-23 14:30:00",
								  "code": "SUCCESS_200",
								  "httpStatus": 200,
								  "message": "호출에 성공했습니다.",
								  "data": null
								}
								""")))
		@ApiErrorCodes(notification = NOTIFICATION_NOT_FOUND, auth = {SUSPENDED, PROFILE_REQUIRED},
				global = {INVALID_HTTP_MESSAGE_PARAMETER, UNAUTHORIZED_REQUEST, SERVER_ERROR},
				details = {
						@ApiErrorCodes.Detail(code = "GLOBAL_400_3", summary = "알림 ID 형식 오류",
								description = "notificationId는 1 이상의 정수로 보낸다."),
						@ApiErrorCodes.Detail(code = "NOTIFICATION_404_1", summary = "알림을 찾을 수 없음",
								description = "요청한 알림이 없거나 현재 로그인한 회원의 알림이 아니다.")
				})
		SuccessResponse<Void> markAsRead(@Parameter(hidden = true) Long userId,
				@Parameter(description = "읽음 처리할 본인 알림 ID.") @Min(1) Long notificationId);
	}
}
