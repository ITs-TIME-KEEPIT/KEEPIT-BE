package com.keepit.rental.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.keepit.clothing.entity.Clothing;
import com.keepit.clothing.entity.ClothingPhoto;
import com.keepit.clothing.entity.LaundryBy;
import com.keepit.clothing.entity.LaundryMethod;
import com.keepit.clothing.entity.PhotoPart;
import com.keepit.clothing.repository.ClothingPhotoRepository;
import com.keepit.global.s3.FileUploader;
import com.keepit.region.entity.Region;
import com.keepit.rental.dto.MyRentalListResponse;
import com.keepit.rental.dto.MyRentalResponse;
import com.keepit.rental.dto.MyRentalRole;
import com.keepit.rental.dto.MyRentalTabsResponse;
import com.keepit.rental.entity.Rental;
import com.keepit.rental.entity.RentalPeriod;
import com.keepit.rental.entity.TradeMethod;
import com.keepit.rental.exception.RentalErrorCode;
import com.keepit.rental.exception.RentalException;
import com.keepit.rental.repository.RentalRepository;
import com.keepit.user.entity.User;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Slice;
import org.springframework.data.domain.SliceImpl;
import org.springframework.test.util.ReflectionTestUtils;

class MyRentalServiceTest {

	private static final LocalDateTime NOW = LocalDateTime.of(2026, 11, 18, 10, 0);
	private static final Pageable FIRST_PAGE = PageRequest.ofSize(20);

	private final RentalRepository rentalRepository = mock(RentalRepository.class);
	private final ClothingPhotoRepository clothingPhotoRepository = mock(ClothingPhotoRepository.class);
	private final FileUploader fileUploader = mock(FileUploader.class);
	private final MyRentalService service = new MyRentalService(rentalRepository, clothingPhotoRepository, fileUploader);

	private User owner;
	private User borrower;
	private Clothing dress;

	@BeforeEach
	void setUp() {
		owner = user(1L, "주인");
		borrower = user(2L, "대여자");
		dress = Clothing.builder()
				.owner(owner).region(Region.builder().sido("서울").sigungu("마포구").open(true).build())
				.title("하객룩 원피스").rentalFee(15000)
				.laundryBy(LaundryBy.BORROWER).laundryMethod(LaundryMethod.DRY_CLEAN)
				.build();
		ReflectionTestUtils.setField(dress, "id", 10L);
		when(fileUploader.getUrl(anyString())).thenAnswer(inv -> "https://img/" + inv.getArgument(0));
		// 지정하지 않은 탭은 빈 묶음으로 둬서, 두 탭을 함께 읽는 경우에도 NPE 없이 흐르게 한다.
		when(rentalRepository.findBorrowedFirstPage(any(), any())).thenReturn(slice(List.of(), false));
		when(rentalRepository.findLentFirstPage(any(), any())).thenReturn(slice(List.of(), false));
	}

	private static User user(Long id, String nickname) {
		User user = User.builder().kakaoId("kakao-" + id).nickname(nickname).build();
		ReflectionTestUtils.setField(user, "id", id);
		return user;
	}

	private Rental rental(Long id) {
		Rental rental = Rental.request(dress, borrower,
				new RentalPeriod(LocalDate.of(2026, 11, 20), LocalDate.of(2026, 11, 22)), TradeMethod.DIRECT, NOW);
		ReflectionTestUtils.setField(rental, "id", id);
		return rental;
	}

	private static Slice<Rental> slice(List<Rental> content, boolean hasNext) {
		return new SliceImpl<>(content, FIRST_PAGE, hasNext);
	}

	private ClothingPhoto front(String key, int sortOrder) {
		return ClothingPhoto.builder().clothing(dress).photoPart(PhotoPart.FRONT).imageKey(key).sortOrder(sortOrder)
				.serverReceivedAt(NOW).build();
	}

	@Test
	void 빌린_옷은_상대가_옷_주인이고_전면_첫_장이_대표_사진이다() {
		when(rentalRepository.findBorrowedFirstPage(eq(2L), any())).thenReturn(slice(List.of(rental(55L)), false));
		when(clothingPhotoRepository.findByClothingIdsAndPart(List.of(10L), PhotoPart.FRONT))
				.thenReturn(List.of(front("clothes/first.jpg", 0), front("clothes/second.jpg", 1)));

		MyRentalTabsResponse result = service.getMyRentals(2L, MyRentalRole.BORROWER, null, 20);

		assertThat(result.lent()).isNull();
		MyRentalResponse card = result.borrowed().content().get(0);
		assertThat(card.rentalId()).isEqualTo(55L);
		assertThat(card.thumbnailUrl()).isEqualTo("https://img/clothes/first.jpg");
		assertThat(card.regionName()).isEqualTo("마포구");
		assertThat(card.counterpartNickname()).isEqualTo("주인");
		assertThat(card.expiresAt()).isEqualTo(NOW.plusHours(48));
		verify(rentalRepository, never()).findLentFirstPage(any(), any());
	}

	@Test
	void 빌려준_옷은_상대가_대여자이고_사진이_없으면_null이다() {
		when(rentalRepository.findLentFirstPage(eq(1L), any())).thenReturn(slice(List.of(rental(55L)), false));
		when(clothingPhotoRepository.findByClothingIdsAndPart(any(), eq(PhotoPart.FRONT))).thenReturn(List.of());

		MyRentalTabsResponse result = service.getMyRentals(1L, MyRentalRole.OWNER, null, 20);

		assertThat(result.borrowed()).isNull();
		MyRentalResponse card = result.lent().content().get(0);
		assertThat(card.counterpartNickname()).isEqualTo("대여자");
		assertThat(card.thumbnailUrl()).isNull();
		verify(fileUploader, never()).getUrl(any());
	}

	@Test
	void 탭을_지정하지_않으면_두_탭을_함께_주고_사진은_한_번만_찾는다() {
		when(rentalRepository.findBorrowedFirstPage(eq(2L), any())).thenReturn(slice(List.of(rental(55L)), false));
		when(rentalRepository.findLentFirstPage(eq(2L), any())).thenReturn(slice(List.of(rental(56L)), false));

		MyRentalTabsResponse result = service.getMyRentals(2L, null, null, 20);

		assertThat(result.borrowed().content()).extracting(MyRentalResponse::rentalId).containsExactly(55L);
		assertThat(result.lent().content()).extracting(MyRentalResponse::rentalId).containsExactly(56L);
		// 두 탭의 옷을 합쳐 한 번에 찾으므로 사진 조회는 탭 수와 무관하게 한 번이다.
		verify(clothingPhotoRepository, times(1)).findByClothingIdsAndPart(any(), any());
		verify(rentalRepository, never()).findBorrowedAfterCursor(any(), any(), any());
	}

	@Test
	void 커서를_주면_그_탭의_다음_묶음을_읽는다() {
		when(rentalRepository.findBorrowedAfterCursor(2L, 123L, PageRequest.ofSize(20)))
				.thenReturn(slice(List.of(rental(100L), rental(99L)), true));

		MyRentalListResponse page = service.getMyRentals(2L, MyRentalRole.BORROWER, 123L, 20).borrowed();

		// 다음 묶음이 있으면 이번 묶음의 마지막 거래 id를 커서로 준다.
		assertThat(page.nextCursor()).isEqualTo(99L);
		assertThat(page.hasNext()).isTrue();
		verify(rentalRepository, never()).findBorrowedFirstPage(any(), any());
	}

	@Test
	void 마지막_묶음이면_커서를_주지_않는다() {
		when(rentalRepository.findLentFirstPage(eq(1L), any())).thenReturn(slice(List.of(rental(55L)), false));

		MyRentalListResponse page = service.getMyRentals(1L, MyRentalRole.OWNER, null, 20).lent();

		assertThat(page.nextCursor()).isNull();
		assertThat(page.hasNext()).isFalse();
	}

	@Test
	void 탭_없이_커서만_보내면_거절한다() {
		// 커서는 탭마다 따로 움직여서 어느 탭의 다음 묶음인지 알 수 없다.
		assertThatThrownBy(() -> service.getMyRentals(2L, null, 123L, 20))
				.isInstanceOf(RentalException.class)
				.extracting("responseCode").isEqualTo(RentalErrorCode.MY_RENTAL_ROLE_REQUIRED);
		verify(rentalRepository, never()).findBorrowedFirstPage(any(), any());
		verify(rentalRepository, never()).findLentFirstPage(any(), any());
	}

	@Test
	void 요청한_개수를_그대로_묶음_크기로_쓴다() {
		service.getMyRentals(2L, MyRentalRole.BORROWER, null, 5);

		verify(rentalRepository).findBorrowedFirstPage(2L, PageRequest.ofSize(5));
	}

	@ParameterizedTest
	@EnumSource(MyRentalRole.class)
	void 닉네임이_없는_활성_상대는_어느_탭에서도_탈퇴로_표시하지_않는다(MyRentalRole role) {
		// 닉네임이 비어 있다는 이유만으로 탈퇴 표시를 적용하지 않는지 양쪽 탭에서 확인한다.
		boolean borrowed = role == MyRentalRole.BORROWER;
		User counterpart = borrowed ? owner : borrower;
		ReflectionTestUtils.setField(counterpart, "nickname", null);
		Slice<Rental> page = slice(List.of(rental(55L)), false);
		if (borrowed) {
			when(rentalRepository.findBorrowedFirstPage(eq(2L), any())).thenReturn(page);
		} else {
			when(rentalRepository.findLentFirstPage(eq(1L), any())).thenReturn(page);
		}

		// 프로필 미완료 회원의 ID와 원래 닉네임 값을 유지한다.
		MyRentalTabsResponse result = service.getMyRentals(borrowed ? 2L : 1L, role, null, 20);
		MyRentalResponse card = (borrowed ? result.borrowed() : result.lent()).content().get(0);
		assertThat(card.counterpartId()).isEqualTo(counterpart.getId());
		assertThat(card.counterpartNickname()).isNull();
	}

	@Test
	void 거래가_없으면_사진을_찾지_않고_빈_묶음() {
		MyRentalListResponse page = service.getMyRentals(2L, MyRentalRole.BORROWER, null, 20).borrowed();

		assertThat(page.content()).isEmpty();
		assertThat(page.hasNext()).isFalse();
		verify(clothingPhotoRepository, never()).findByClothingIdsAndPart(any(), any());
	}

}
