package com.keepit.notification.push;

import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Function;

/** 테스트에서 실제 푸시 대신 발송 요청을 기록하고 설정한 결과를 반환한다. */
public class RecordingPushSender implements PushSender {

	private final List<Call> calls = new CopyOnWriteArrayList<>();
	private final Map<String, Function<PushMessage, PushSendResult>> responses = new ConcurrentHashMap<>();

	@Override
	public boolean isEnabled() {
		return true;
	}

	@Override
	public PushSendResult send(String token, PushMessage message) {
		// 동시 실행도 확인할 수 있도록 응답을 반환하기 전에 토큰과 메시지를 기록한다.
		calls.add(new Call(token, message));
		var response = responses.get(token);
		return response == null ? new PushSendResult.Sent() : response.apply(message);
	}

	public void respondWith(String token, PushSendResult result) {
		onSend(token, message -> result);
	}

	public void onSend(String token, Function<PushMessage, PushSendResult> response) {
		// 토큰별로 결과, 발송 중 검사 또는 대기 동작을 설정한다.
		responses.put(token, response);
	}

	public List<String> sentTokens() {
		return calls.stream().map(Call::token).toList();
	}

	public List<Call> calls() {
		return List.copyOf(calls);
	}

	public void reset() {
		calls.clear();
		responses.clear();
	}

	public record Call(String token, PushMessage message) {
	}
}
