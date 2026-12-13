package com.keepit.rental.entity;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

class RentalStatusTest {

	@ParameterizedTest(name = "{0}")
	@EnumSource(value = RentalStatus.class, names = {"ACCEPTED", "HANDED_OVER", "RECEIVED", "RETURNED"})
	void 수락부터_반납까지는_진행_중이다(RentalStatus status) {
		// 수락 후 반납 확인 전까지의 네 상태를 진행 중으로 판단한다.
		assertThat(status.isInProgress()).isTrue();
	}

	@ParameterizedTest(name = "{0}")
	@EnumSource(value = RentalStatus.class, names = {"ACCEPTED", "HANDED_OVER", "RECEIVED", "RETURNED"},
			mode = EnumSource.Mode.EXCLUDE)
	void 수락부터_반납까지의_네_상태를_제외하면_진행_중이_아니다(RentalStatus status) {
		// 수락 대기나 종료에 해당하는 상태는 진행 중으로 집계하지 않는다.
		assertThat(status.isInProgress()).isFalse();
	}

	@Test
	void 조회_조건에는_진행_중인_네_상태만_들어간다() {
		// 쿼리에 넘길 상태 집합에 진행 중인 네 상태만 들어 있는지 확인한다.
		assertThat(RentalStatus.IN_PROGRESS).containsExactlyInAnyOrder(
				RentalStatus.ACCEPTED, RentalStatus.HANDED_OVER, RentalStatus.RECEIVED, RentalStatus.RETURNED);
	}

	@Test
	void 진행_중_상태_집합은_수정할_수_없다() {
		// 호출자가 조회 기준에 신청 상태를 추가하려 하면 예외가 발생한다.
		assertThatThrownBy(() -> RentalStatus.IN_PROGRESS.add(RentalStatus.REQUESTED))
				.isInstanceOf(UnsupportedOperationException.class);
	}

}
