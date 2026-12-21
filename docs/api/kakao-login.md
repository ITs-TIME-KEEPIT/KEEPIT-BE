# 카카오 로그인과 프로필 등록

## 모바일 로그인

앱이 카카오 모바일 SDK로 로그인한 뒤 발급받은 카카오 액세스 토큰을 HTTPS로 백엔드에 전달한다. 앱이 로그인을 취소하면 백엔드 요청을 보내지 않는다.

```http
POST /api/v1/auth/kakao/login
Authorization: Bearer <카카오 SDK 액세스 토큰>
```

`Authorization: <카카오 SDK 액세스 토큰>`처럼 `Bearer ` 접두사를 생략할 수도 있다. 요청 본문은 비워 둔다. `Authorization` 헤더가 없거나 형식이 잘못되면 HTTP 400과 `AUTH_400_1`을 반환한다. 예전 형식대로 JSON 본문에만 `accessToken`을 보낸 요청도 이 오류를 반환한다.

Swagger UI의 **Authorize**에서 토큰 값만 입력하면 Swagger UI가 헤더에 `Bearer ` 접두사를 붙인다.

| 입력란 | 넣을 토큰 | 적용 API |
|---|---|---|
| `kakaoBearerAuth` | 카카오가 발급한 accessToken (카카오 SDK 로그인 결과) | `POST /api/v1/auth/kakao/login` 하나 |
| `bearerAuth` | KEEPIT `accessToken`, 프로필 등록 전에는 `signupToken` | 일반 API와 프로필 등록 |
| `keepitRefreshBearerAuth` | 로그인 또는 프로필 등록 응답의 KEEPIT `refreshToken` | `POST /api/v1/auth/kakao/refresh` |

백엔드는 카카오 토큰 정보 API로 남은 유효 시간, 회원번호 및 발급 앱 ID를 확인한다. `KAKAO_APP_ID`는 카카오 디벨로퍼스에 표시되는 숫자 앱 ID이며 기본값은 1659627이다. 만료·무효 토큰과 다른 앱의 토큰은 401, 카카오 응답 장애는 502로 처리한다.

## 화면 전환

| 시점 | 응답 | 앱 동작 |
|---|---|---|
| 로그인 성공 | 200, data.status = PROFILE_REQUIRED | signupToken을 등록에만 사용하고 프로필 생성 화면으로 이동 |
| 로그인·프로필 완료 | 200, data.status = AUTHENTICATED | accessToken과 refreshToken을 보관하고 홈으로 이동 |
| 프로필 제출 | 400, code = AUTH_400_5 | 같은 프로필 화면에서 두 필수 동의를 확인하고 다시 제출 |
| 보호된 API 호출 | 403, code = AUTH_403_2 | 프로필 화면으로 이동. 등록 토큰이 없거나 만료됐으면 카카오 로그인부터 재개 |
| 보호된 API 호출 | 403, code = AUTH_403_1 | 정지 안내 |
| 보호된 API 호출 | 401, code = GLOBAL_401 | 보관한 KEEPIT `refreshToken`이 있으면 재발급 요청. 등록 중이면 로그인 재개 |
| 토큰 재발급 | 401, code = AUTH_401_3 | 카카오 로그인 재개 |
| 토큰 재발급 | 403, code = AUTH_403_1 | 로그인을 재개하지 않고 정지 안내 |

앱 시작·복귀·딥링크 진입 시에도 같은 규칙을 적용한다. 프로필 입력 중 앱을 닫아도 다음 카카오 로그인은 동일한 회원을 찾아 PROFILE_REQUIRED를 반환한다. 앱이 받은 로그인 응답의 data.status로 이동할 화면을 결정한다.

## KEEPIT 토큰 재발급

```http
POST /api/v1/auth/kakao/refresh
Authorization: Bearer <KEEPIT refreshToken>
```

요청 본문은 비워 두며 `Bearer` 접두사는 생략할 수 있다. 성공하면 `data.status=AUTHENTICATED`와 새 `accessToken`, `refreshToken`이 반환된다. 앱은 두 토큰을 함께 저장한다. 기존 리프레시 토큰은 교체되며, 같은 토큰으로 동시에 요청하면 한 건만 성공한다.

헤더가 없거나 형식이 잘못되면 `400 AUTH_400_4`, 토큰이 만료됐거나 더 이상 유효하지 않으면 `401 AUTH_401_3`, 정지 회원은 `403 AUTH_403_1`을 반환한다.

## KEEPIT 로그아웃

```http
POST /api/v1/auth/logout
Authorization: Bearer <KEEPIT accessToken>
```

요청 본문은 비워 둔다. 성공하면 `200 SUCCESS_200`과 `Cache-Control: no-store`를 반환하며 `data`는 `null`이다. 서버가 회원당 하나인 리프레시 토큰을 삭제하면 해당 세션의 액세스 토큰도 모두 무효화되어 모든 기기에서 로그아웃된다.

토큰이 없거나 만료됐거나 이미 로그아웃한 세션의 토큰이면 `401 GLOBAL_401`을 반환한다. 이전 세션의 중복 로그아웃 요청이 재로그인 후에 처리돼도 새 세션은 유지된다. 유효한 액세스 토큰을 보낸 정지 회원에게는 `403 AUTH_403_1`, 가입 토큰(`signupToken`)을 보낸 미등록 회원에게는 `403 AUTH_403_2`를 반환한다.

앱은 요청 결과와 관계없이 저장한 KEEPIT 토큰을 삭제하고 로그인 화면으로 이동한다. 카카오 SDK 로그아웃은 앱에서 처리한다.

## 회원 탈퇴

탈퇴할 회원의 KEEPIT 액세스 토큰을 보낸다. 서버가 토큰에서 회원과 세션을 확인하므로 본문에 회원 ID나 동의 여부를 넣지 않는다.

```http
POST /api/v1/users/me/delete
Authorization: Bearer <KEEPIT accessToken>
Content-Type: application/json

{
  "reasonCode": "ETC",
  "reasonDetail": "거래 과정에서 확인해야 하는 단계가 많았어요."
}
```

### 사유 입력

두 필드는 모두 선택 사항이다. **사유를 선택하지 않아도 본문에 `{}`를 보낸다.** 기타 외의 사유는 `{"reasonCode":"NO_DESIRED_CLOTHES"}`처럼 코드만 보낸다.

| `reasonCode` | 앱 표시 문구 |
|---|---|
| `NO_DESIRED_CLOTHES` | 원하는 옷이 없어요 |
| `RENTAL_PROCESS_DIFFICULT` | 거래 과정이 번거로워요 |
| `USING_ANOTHER_SERVICE` | 다른 서비스를 써요 |
| `ETC` | 기타 |

- `reasonCode`는 대소문자를 구분한다. 생략하거나 `null`을 보낼 수 있다. 빈 문자열이나 공백이 들어간 코드는 거절한다.
- `reasonDetail`은 `reasonCode`가 `ETC`일 때만 저장한다. 양끝 공백을 제거한 뒤 유니코드 코드포인트 기준 500자까지 허용하며, 비어 있어도 탈퇴할 수 있다. 코드가 없거나 다른 코드이면 직접 입력은 무시한다.
- 사유를 선택하면 회원 ID 없이 사유 코드, 기타 입력 내용, 탈퇴 날짜만 별도로 저장한다. 사유를 선택하지 않으면 사유 기록을 만들지 않는다.

### 응답별 앱 동작

**탈퇴 성공 시에만 저장한 KEEPIT 토큰 두 개를 삭제한다.** 서버가 카카오 연결을 끊으므로 앱에서 카카오 SDK의 연결 끊기를 따로 호출하지 않는다.

| 응답 | 상황과 앱 동작 |
|---|---|
| `200 SUCCESS_200` | `Cache-Control: no-store`이고 `data`는 `null`이다. 모든 기기의 KEEPIT 세션이 종료된다. 앱은 토큰을 삭제하고 로그인 화면으로 이동한다. |
| `400 USER_400_2` | 사유 코드나 기타 입력 길이를 확인하고 입력을 고쳐 다시 제출한다. |
| `400 GLOBAL_400_2` | 본문이 없거나 JSON 형식이 잘못됐다. 사유가 없으면 `{}`를 보낸다. |
| `401 GLOBAL_401` | 토큰이 없거나 유효하지 않거나 세션이 종료됐다. 로그인 상태를 다시 확인한다. |
| `403 AUTH_403_1` | 정지 회원에게 계정 정지 안내를 표시한다. |
| `403 AUTH_403_2` | 가입 토큰으로 요청했다. 프로필 등록 화면으로 이동한다. |
| `409 USER_409_1` | 빌리거나 빌려준 거래가 진행 중이다. 로그인 상태를 유지하고 거래가 끝난 뒤 다시 요청하도록 안내한다. |
| `409 USER_409_2` | 참여한 거래에 처리 중인 신고가 있다. 로그인 상태를 유지하고 신고 처리가 끝난 뒤 다시 요청하도록 안내한다. |
| `502 USER_502_1` | 서버가 카카오 연결 해제를 확인하지 못해 KEEPIT 탈퇴 처리를 취소했다. 로그인 상태를 유지하고 잠시 후 같은 유효한 액세스 토큰으로 다시 요청한다. |

진행 중인 거래(`ACCEPTED`·`HANDED_OVER`·`RECEIVED`·`RETURNED`)와 처리 중인 신고(`RECEIVED`·`REVIEWING`)가 모두 있으면 `USER_409_1`을 먼저 반환한다. 신고는 어느 쪽이 접수했든 해당 거래의 두 참여자 모두에게 적용된다. 카카오 응답이 늦어 첫 요청이 실패했더라도 다시 요청할 때 이미 연결이 끊긴 것으로 확인되면 탈퇴를 완료한다.

### 탈퇴 후 데이터와 재가입

- **즉시 삭제** — 카카오 ID, 닉네임, 전화번호, 프로필 사진 키, 약관·개인정보 동의 시각, 정지 이력, 받은 알림과 로그인 세션을 지운다. 지역과 권한은 기본값으로 되돌린다. 신청·거래 이력이 없는 옷과 쓰이지 않는 이미지도 삭제한다. 프로필 사진 등 삭제 대상 파일은 탈퇴가 확정된 직후 삭제하고 실패하면 다시 시도한다.
- **거래 기록 보관** — 기존 회원 ID와 거래 내역, 상태 이력, 거래 증빙 사진, 신고·손해배상 기록은 남는다. 신청·거래 이력이 있는 옷은 목록과 검색에서 숨기고 등록 사진은 보관한다. 거래 상대에게 닉네임은 `탈퇴한 회원`으로 표시하고 전화번호와 프로필 사진은 공개하지 않는다.
- **재가입** — 카카오 연결이 끊기면 카카오 토큰이 폐기되고 동의가 철회된다. 같은 카카오 계정으로 다시 로그인해도 카카오 동의 화면이 다시 나온다. 새 회원 ID로 `PROFILE_REQUIRED`를 받으면 프로필을 등록하고 필수 약관에 다시 동의한다. 이전 옷·거래·집계는 새 계정으로 이어지지 않는다.

## 닉네임 중복 확인

프로필 등록 전 중복 확인 버튼을 누르면 `GET /api/v1/users/nickname/availability?nickname=옷장정리`를 호출한다. 인증이 필요 없는 공개 API이므로 `Authorization` 헤더 없이 보낸다.

```bash
curl --get 'https://api.example.com/api/v1/users/nickname/availability' \
  --data-urlencode 'nickname=옷장정리'
```

| 응답 | 의미 |
|---|---|
| `200`, `data.available: true` | 조회 시점에 사용 가능한 닉네임 |
| `200`, `data.available: false` | 이미 사용 중인 닉네임 |
| `400 GLOBAL_400_3` | `nickname` 쿼리 파라미터 누락 |
| `400 AUTH_400_2` | 빈 값, 공백만 있는 값 또는 닉네임 규칙 위반 |

중복 확인은 닉네임을 예약하지 않는다. 다른 회원이 먼저 등록해 프로필 제출 시 `409 AUTH_409_2`를 받으면 사용자에게 다른 닉네임을 입력하도록 안내한다. 입력이 바뀌면 이전 확인 결과를 지우고, 이전 입력에 대한 응답이 늦게 도착하면 화면에 표시하지 않는다. 응답은 캐시하지 않는다(`Cache-Control: no-store`).

## 프로필 제출

앱은 `POST /api/v1/users/profile`에 `multipart/form-data`로 프로필을 제출한다. 요청 헤더에 `Authorization: Bearer <signupToken>`을 보낸다.

| 필드 | 필수 여부 | 값 |
|---|---|---|
| `nickname` | 필수 | 양끝 ASCII 공백 제거 후 완성형 한글(가~힣)·영문·숫자 2~10자. 남은 공백과 특수문자는 사용할 수 없다. 대소문자를 구분하며 다른 회원과 중복할 수 없다. |
| `phone` | 필수 | 입력 원문 그대로 ASCII 숫자 1~20자리 |
| `termsAgreed` | 필수 | 서비스 이용약관에 동의하면 `true`를 보낸다. |
| `privacyAgreed` | 필수 | 개인정보 처리방침에 동의하면 `true`를 보낸다. |
| `profileImage` | 선택 | JPEG·PNG 파일. 확장자는 실제 파일 형식과 같아야 한다. |

```bash
curl -X POST 'https://api.example.com/api/v1/users/profile' \
  -H "Authorization: Bearer ${SIGNUP_TOKEN}" \
  -F 'nickname=새회원' \
  -F 'phone=01012345678' \
  -F 'termsAgreed=true' \
  -F 'privacyAgreed=true'
```

네 필수 필드 중 하나라도 빠지면 등록 토큰을 검사하기 전에 `400 GLOBAL_400_3`을 반환한다. 동의 필드에 빈 문자열, 공백만 있는 값 또는 불리언으로 해석할 수 없는 값을 보내도 같은 오류를 반환한다.

닉네임이나 전화번호를 빈 값, 공백 또는 잘못된 형식으로 보내면 서비스에서 각각 `400 AUTH_400_2`, `400 AUTH_400_3`을 반환한다. 등록하려면 두 필수 동의에 `true`를 보낸다. 등록 토큰·프로필 입력·회원 상태 검사를 통과한 뒤 동의 값 중 하나라도 `false`로 해석되면 `400 AUTH_400_5`를 반환한다.

400이면 앱은 같은 화면에서 해당 입력을 수정하고 두 필수 동의를 다시 확인한 뒤 제출한다. 401이면 로그인을 재개한다. 409에서는 응답 코드를 확인한다. `AUTH_409_1`이면 등록이 끝났으므로 다시 로그인한다. `AUTH_409_2`이면 프로필 입력 화면에서 다른 닉네임으로 다시 제출한다.

이전 형식의 액세스 토큰을 쓰던 앱은 401 응답 시 카카오 로그인을 한 번 다시 진행한다. 일반 재로그인은 다른 기기의 액세스 토큰 유효 기간을 유지한다. 탈퇴하면 모든 기기의 기존 토큰이 즉시 무효화되며 재가입해도 다시 쓸 수 없다.

토큰을 포함한 성공 응답은 캐시하지 않는다. 프로필 완료 전에는 일반 로그인 토큰을 발급하지 않는다.

## 내 프로필 수정

앱은 `PATCH /api/v1/users/me`에 `multipart/form-data`로 변경한 항목을 제출한다. 요청 헤더에 `Authorization: Bearer <KEEPIT accessToken>`을 보낸다. 토큰으로 확인한 본인의 프로필만 수정한다.

| 필드 | 필수 여부 | 값 |
|---|---|---|
| `nickname` | 선택 | 양끝 일반 공백(U+0020) 제거 후 완성형 한글(가~힣)·영문·숫자 2~10자. 본인 닉네임은 다시 저장할 수 있다. 대소문자를 구분한다. 탈퇴 직후 기존 닉네임을 사용할 수 있고 정지 회원의 닉네임은 사용할 수 없다. |
| `phone` | 선택 | ASCII 숫자 1~20자리 문자열. 화면의 `010-1234-5678`은 `01012345678`로 보내고 앞자리 0을 유지한다. |
| `profileImage` | 선택 | JPEG·PNG 파일. 확장자가 실제 파일 형식과 같아야 한다. |

생략한 항목은 기존 값을 유지한다. 닉네임이나 전화번호에 빈 문자열을 보내면 각각 `AUTH_400_2`, `AUTH_400_3`을 반환한다. 세 항목을 모두 생략하거나 파일명과 내용이 모두 빈 미선택 사진 파트만 보내면 `USER_400_1`을 반환한다. 사진 교체가 커밋되면 서버가 옛 파일 삭제를 시도한다. 옛 파일 삭제가 실패해도 교체는 성공으로 처리한다. 수정 요청 자체가 실패하면 기존 프로필과 사진을 유지한다.

### 요청 예시

닉네임만 수정한다.

```bash
curl -X PATCH 'https://api.example.com/api/v1/users/me' \
  -H "Authorization: Bearer ${ACCESS_TOKEN}" \
  -F 'nickname=새별'
```

사진만 교체한다.

```bash
curl -X PATCH 'https://api.example.com/api/v1/users/me' \
  -H "Authorization: Bearer ${ACCESS_TOKEN}" \
  -F 'profileImage=@profile.png'
```

### 200 응답

응답 본문은 `GET /api/v1/users/me`와 같은 형식이다.

```json
{
  "success": true,
  "timestamp": "2026-12-10 14:30:00",
  "code": "SUCCESS_200",
  "httpStatus": 200,
  "message": "호출에 성공했습니다.",
  "data": {
    "userId": 42,
    "nickname": "새별",
    "profileImageUrl": "/local-images/profiles/42.jpg",
    "region": {"regionId": 14, "sido": "서울", "sigungu": "마포구"},
    "phone": "01012345678",
    "clothesCount": 3,
    "inProgressRentalCount": 2,
    "completedRentalCount": 5
  }
}
```

### 오류 응답

| 응답 | 발생 조건 |
|---|---|
| `400 AUTH_400_2` | 닉네임이 비었거나 정규화 후 길이 또는 문자 규칙을 위반함 |
| `400 AUTH_400_3` | 전화번호가 비었거나 ASCII 숫자 1~20자리가 아님 |
| `400 USER_400_1` | 수정 항목을 모두 생략했거나 미선택 사진 파트만 제출함 |
| `400 IMAGE_400_1` | 사진 파일명은 있으나 내용이 비어 있음 |
| `400 IMAGE_400_2` | JPEG·PNG 시그니처를 확인할 수 없거나 실제 파일 형식과 확장자가 다름 |
| `401 GLOBAL_401` | KEEPIT 액세스 토큰이 없거나 만료됐거나 무효임 |
| `403 AUTH_403_1` | 정지된 회원 |
| `403 AUTH_403_2` | 프로필 등록을 완료하지 않은 회원 |
| `409 AUTH_409_2` | 다른 회원이 정규화한 닉네임을 이미 사용 중임 |

**400 · 수정 항목 없음**

```json
{
  "success": false,
  "timestamp": "2026-12-10 14:30:00",
  "code": "USER_400_1",
  "httpStatus": 400,
  "message": "닉네임, 전화번호, 프로필 사진 중 하나 이상을 보내 주세요.",
  "data": null
}
```

**401 · 인증 필요**

```json
{
  "success": false,
  "timestamp": "2026-12-10 14:30:00",
  "code": "GLOBAL_401",
  "httpStatus": 401,
  "message": "인증이 필요합니다.",
  "data": null
}
```

**403 · 프로필 등록 필요**

```json
{
  "success": false,
  "timestamp": "2026-12-10 14:30:00",
  "code": "AUTH_403_2",
  "httpStatus": 403,
  "message": "서비스를 이용하려면 프로필 등록을 완료해 주세요.",
  "data": null
}
```

**409 · 사용 중인 닉네임**

```json
{
  "success": false,
  "timestamp": "2026-12-10 14:30:00",
  "code": "AUTH_409_2",
  "httpStatus": 409,
  "message": "이미 사용 중인 닉네임입니다. 다른 닉네임을 입력해 주세요.",
  "data": null
}
```

### 프론트 연동

1. 수정 화면을 열면 `GET /api/v1/users/me` 응답의 `data`로 초기값을 채운다.
2. 바뀐 항목만 multipart 파트에 담는다. 바뀐 사항이 없으면 저장 요청을 보내지 않는다.
3. 저장에 성공하면 응답의 `data`를 마이페이지에 반영한다.

## 닉네임 중복 기준

닉네임은 양끝 ASCII 공백을 제거한 뒤 비교한다. V8부터는 대소문자를 구분하는 바이너리 비교를 사용한다. `Mint`와 `mint`는 서로 다른 닉네임이고, `"  Mint "`로 등록하면 `Mint`를 점유한다. 탈퇴가 완료되면 닉네임이 즉시 해제된다. 다른 회원이 먼저 등록하면 재가입할 때 새 닉네임을 골라야 한다. 정지 회원은 닉네임을 계속 점유한다.

### V5 적용 당시 기록

아래 쿼리는 V5 고유 인덱스를 만들기 전에 당시 정렬 규칙(`utf8mb4_unicode_ci`)에서 충돌하는 닉네임을 확인하기 위한 것이다. V5에서 구분한 닉네임은 V8에서도 구분하므로 기존 데이터에서 새 중복이 생기지 않는다.

```sql
SELECT TRIM(nickname) AS nickname, COUNT(*) AS members, GROUP_CONCAT(id ORDER BY id) AS member_ids
FROM users
WHERE OCTET_LENGTH(TRIM(nickname)) > 0
GROUP BY TRIM(nickname)
HAVING COUNT(*) > 1;
```
