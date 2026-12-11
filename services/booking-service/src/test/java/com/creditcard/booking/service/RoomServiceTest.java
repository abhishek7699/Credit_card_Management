package com.creditcard.booking.service;

import com.creditcard.booking.controller.dto.RoomBoardResponse;
import com.creditcard.booking.domain.Booking;
import com.creditcard.booking.domain.BookingSource;
import com.creditcard.booking.domain.BookingStatus;
import com.creditcard.booking.domain.Charge;
import com.creditcard.booking.domain.ChargeType;
import com.creditcard.booking.domain.CheckoutAttemptStatus;
import com.creditcard.booking.domain.CheckoutPaymentAttempt;
import com.creditcard.booking.domain.Room;
import com.creditcard.booking.domain.RoomStatus;
import com.creditcard.booking.exception.InvalidRoomStatusTransitionException;
import com.creditcard.booking.exception.RoomNotFoundException;
import com.creditcard.booking.repository.BookingRepository;
import com.creditcard.booking.repository.ChargeRepository;
import com.creditcard.booking.repository.CheckoutPaymentAttemptRepository;
import com.creditcard.booking.repository.RoomRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.test.util.ReflectionTestUtils;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class RoomServiceTest {

    @Mock
    private RoomRepository roomRepository;
    @Mock
    private BookingRepository bookingRepository;
    @Mock
    private ChargeRepository chargeRepository;
    @Mock
    private CheckoutPaymentAttemptRepository checkoutPaymentAttemptRepository;

    private RoomService service;

    @BeforeEach
    void setUp() {
        service = new RoomService(roomRepository, bookingRepository, chargeRepository, checkoutPaymentAttemptRepository);
    }

    private static Room room(UUID id, String number, int floor, int position, RoomStatus status) {
        Room room = new Room();
        ReflectionTestUtils.setField(room, "id", id);
        room.setRoomNumber(number);
        room.setRoomType("STANDARD");
        room.setFloor(floor);
        room.setPosition(position);
        room.setStatus(status);
        return room;
    }

    /** No legacy marker, a non-zero rate-locked room cost -- the realistic default for
     *  a booking created under the 2026-10-31 rework, where room cost alone already
     *  creates a balance due the instant the guest is checked in. */
    private static Booking checkedInBooking(UUID roomId) {
        Booking booking = new Booking();
        ReflectionTestUtils.setField(booking, "id", UUID.randomUUID());
        booking.setRoomId(roomId);
        booking.setFirstName("Jane");
        booking.setLastName("Doe");
        booking.setCheckIn(LocalDate.of(2026, 12, 1));
        booking.setCheckOut(LocalDate.of(2026, 12, 3));
        booking.setStatus(BookingStatus.CHECKED_IN);
        booking.setRoomChargeAmount(new BigDecimal("200.00"));
        return booking;
    }

    private static Booking arrivingTodayBooking(UUID roomId) {
        Booking booking = new Booking();
        ReflectionTestUtils.setField(booking, "id", UUID.randomUUID());
        booking.setRoomId(roomId);
        booking.setFirstName("John");
        booking.setLastName("Smith");
        booking.setCheckIn(LocalDate.now());
        booking.setCheckOut(LocalDate.now().plusDays(2));
        booking.setStatus(BookingStatus.CONFIRMED);
        return booking;
    }

    @Test
    void getBoard_groupsByFloor_ordersByPosition_andOnlyOccupiedRoomsCarryGuestDetails() {
        UUID occupiedRoomId = UUID.randomUUID();
        Room floor1Pos1 = room(UUID.randomUUID(), "101", 1, 1, RoomStatus.VACANT_CLEAN);
        Room floor1Pos2 = room(occupiedRoomId, "102", 1, 2, RoomStatus.OCCUPIED);
        Room floor2Pos1 = room(UUID.randomUUID(), "201", 2, 1, RoomStatus.DIRTY);
        Booking occupant = checkedInBooking(occupiedRoomId);
        when(roomRepository.findAllByOrderByFloorAscPositionAsc())
                .thenReturn(List.of(floor1Pos1, floor1Pos2, floor2Pos1));
        when(bookingRepository.findByStatus(BookingStatus.CHECKED_IN))
                .thenReturn(List.of(occupant));
        when(bookingRepository.findByStatusAndCheckIn(BookingStatus.CONFIRMED, LocalDate.now()))
                .thenReturn(List.of());

        List<RoomBoardResponse> board = service.getBoard();

        assertThat(board).hasSize(2);
        assertThat(board.get(0).floor()).isEqualTo(1);
        assertThat(board.get(0).rooms()).hasSize(2);
        assertThat(board.get(0).rooms().get(0).roomNumber()).isEqualTo("101");
        assertThat(board.get(0).rooms().get(0).guestName()).isNull();
        assertThat(board.get(0).rooms().get(0).currentBookingId()).isNull();
        assertThat(board.get(0).rooms().get(1).roomNumber()).isEqualTo("102");
        assertThat(board.get(0).rooms().get(1).status()).isEqualTo(RoomStatus.OCCUPIED);
        assertThat(board.get(0).rooms().get(1).guestName()).isEqualTo("Jane Doe");
        assertThat(board.get(0).rooms().get(1).checkIn()).isEqualTo(LocalDate.of(2026, 12, 1));
        assertThat(board.get(0).rooms().get(1).checkOut()).isEqualTo(LocalDate.of(2026, 12, 3));
        assertThat(board.get(0).rooms().get(1).currentBookingId()).isEqualTo(occupant.getId());

        assertThat(board.get(1).floor()).isEqualTo(2);
        assertThat(board.get(1).rooms()).hasSize(1);
        assertThat(board.get(1).rooms().get(0).guestName()).isNull();
        assertThat(board.get(1).rooms().get(0).checkIn()).isNull();

        // US3: hasBalanceDue is present only for the occupied room, null for every
        // other room regardless of its status. True here even with no charges added --
        // the occupant's room cost alone already creates a balance (2026-10-31 rework).
        assertThat(board.get(0).rooms().get(0).hasBalanceDue()).isNull();
        assertThat(board.get(0).rooms().get(1).hasBalanceDue()).isTrue();
        assertThat(board.get(1).rooms().get(0).hasBalanceDue()).isNull();
    }

    @Test
    void getBoard_occupiedRoomWithCharges_hasBalanceDueTrue() {
        UUID roomId = UUID.randomUUID();
        Room occupiedRoom = room(roomId, "101", 1, 1, RoomStatus.OCCUPIED);
        Booking occupant = checkedInBooking(roomId);
        Charge charge = new Charge();
        charge.setBookingId(occupant.getId());
        charge.setType(ChargeType.MINIBAR);
        charge.setDescription("Soda");
        charge.setAmount(new BigDecimal("6.00"));
        when(roomRepository.findAllByOrderByFloorAscPositionAsc()).thenReturn(List.of(occupiedRoom));
        when(bookingRepository.findByStatus(BookingStatus.CHECKED_IN)).thenReturn(List.of(occupant));
        when(bookingRepository.findByStatusAndCheckIn(BookingStatus.CONFIRMED, LocalDate.now()))
                .thenReturn(List.of());
        when(chargeRepository.findByBookingIdIn(List.of(occupant.getId()))).thenReturn(List.of(charge));

        List<RoomBoardResponse> board = service.getBoard();

        assertThat(board.get(0).rooms().get(0).hasBalanceDue()).isTrue();
    }

    @Test
    void getBoard_occupiedRoomNoCharges_roomCostAloneCreatesBalanceDue_hasBalanceDueTrue() {
        UUID roomId = UUID.randomUUID();
        Room occupiedRoom = room(roomId, "101", 1, 1, RoomStatus.OCCUPIED);
        Booking occupant = checkedInBooking(roomId); // no legacy marker, roomChargeAmount 200.00
        when(roomRepository.findAllByOrderByFloorAscPositionAsc()).thenReturn(List.of(occupiedRoom));
        when(bookingRepository.findByStatus(BookingStatus.CHECKED_IN)).thenReturn(List.of(occupant));
        when(bookingRepository.findByStatusAndCheckIn(BookingStatus.CONFIRMED, LocalDate.now()))
                .thenReturn(List.of());

        List<RoomBoardResponse> board = service.getBoard();

        assertThat(board.get(0).rooms().get(0).hasBalanceDue()).isTrue();
    }

    @Test
    void getBoard_occupiedLegacyBookingNoCharges_roomCostAlreadyPaidAtBooking_hasBalanceDueFalse() {
        UUID roomId = UUID.randomUUID();
        Room occupiedRoom = room(roomId, "101", 1, 1, RoomStatus.OCCUPIED);
        Booking occupant = checkedInBooking(roomId);
        occupant.setLegacyRoomPaymentTransactionId("txn-legacy-board"); // already paid at booking, pre-rework
        when(roomRepository.findAllByOrderByFloorAscPositionAsc()).thenReturn(List.of(occupiedRoom));
        when(bookingRepository.findByStatus(BookingStatus.CHECKED_IN)).thenReturn(List.of(occupant));
        when(bookingRepository.findByStatusAndCheckIn(BookingStatus.CONFIRMED, LocalDate.now()))
                .thenReturn(List.of());

        List<RoomBoardResponse> board = service.getBoard();

        assertThat(board.get(0).rooms().get(0).hasBalanceDue()).isFalse();
    }

    @Test
    void getBoard_occupiedRoomWithChargesFullyPaidAtCheckout_hasBalanceDueFalse() {
        UUID roomId = UUID.randomUUID();
        Room occupiedRoom = room(roomId, "101", 1, 1, RoomStatus.OCCUPIED);
        Booking occupant = checkedInBooking(roomId);
        occupant.setRoomChargeAmount(BigDecimal.ZERO); // isolate this test to the charge/payment math alone
        Charge charge = new Charge();
        charge.setBookingId(occupant.getId());
        charge.setType(ChargeType.MINIBAR);
        charge.setDescription("Soda");
        charge.setAmount(new BigDecimal("6.00"));
        CheckoutPaymentAttempt paidAttempt = new CheckoutPaymentAttempt();
        paidAttempt.setBookingId(occupant.getId());
        paidAttempt.setAmount(new BigDecimal("6.00"));
        paidAttempt.setStatus(CheckoutAttemptStatus.AUTHORIZED);
        when(roomRepository.findAllByOrderByFloorAscPositionAsc()).thenReturn(List.of(occupiedRoom));
        when(bookingRepository.findByStatus(BookingStatus.CHECKED_IN)).thenReturn(List.of(occupant));
        when(bookingRepository.findByStatusAndCheckIn(BookingStatus.CONFIRMED, LocalDate.now()))
                .thenReturn(List.of());
        when(chargeRepository.findByBookingIdIn(List.of(occupant.getId()))).thenReturn(List.of(charge));
        when(checkoutPaymentAttemptRepository.findByBookingIdInAndStatusIn(List.of(occupant.getId()),
                List.of(CheckoutAttemptStatus.AUTHORIZED, CheckoutAttemptStatus.LATE_AUTHORIZED)))
                .thenReturn(List.of(paidAttempt));

        List<RoomBoardResponse> board = service.getBoard();

        assertThat(board.get(0).rooms().get(0).hasBalanceDue()).isFalse();
    }

    @Test
    void getBoard_nonOccupiedRoom_hasBalanceDueAbsent() {
        UUID roomId = UUID.randomUUID();
        Room vacantRoom = room(roomId, "101", 1, 1, RoomStatus.VACANT_CLEAN);
        when(roomRepository.findAllByOrderByFloorAscPositionAsc()).thenReturn(List.of(vacantRoom));
        when(bookingRepository.findByStatus(BookingStatus.CHECKED_IN)).thenReturn(List.of());
        when(bookingRepository.findByStatusAndCheckIn(BookingStatus.CONFIRMED, LocalDate.now()))
                .thenReturn(List.of());

        List<RoomBoardResponse> board = service.getBoard();

        assertThat(board.get(0).rooms().get(0).hasBalanceDue()).isNull();
    }

    @Test
    void getBoard_noRooms_returnsEmptyBoard() {
        when(roomRepository.findAllByOrderByFloorAscPositionAsc()).thenReturn(List.of());
        when(bookingRepository.findByStatus(BookingStatus.CHECKED_IN)).thenReturn(List.of());
        when(bookingRepository.findByStatusAndCheckIn(BookingStatus.CONFIRMED, LocalDate.now()))
                .thenReturn(List.of());

        assertThat(service.getBoard()).isEmpty();
    }

    @Test
    void getBoard_roomWithConfirmedBookingArrivingToday_populatesArrivingFields() {
        UUID roomId = UUID.randomUUID();
        Room vacantRoom = room(roomId, "101", 1, 1, RoomStatus.VACANT_CLEAN);
        Booking arriving = arrivingTodayBooking(roomId);
        arriving.setSource(BookingSource.ONLINE);
        when(roomRepository.findAllByOrderByFloorAscPositionAsc()).thenReturn(List.of(vacantRoom));
        when(bookingRepository.findByStatus(BookingStatus.CHECKED_IN)).thenReturn(List.of());
        when(bookingRepository.findByStatusAndCheckIn(BookingStatus.CONFIRMED, LocalDate.now()))
                .thenReturn(List.of(arriving));

        List<RoomBoardResponse> board = service.getBoard();

        var entry = board.get(0).rooms().get(0);
        assertThat(entry.arrivingBookingId()).isEqualTo(arriving.getId());
        assertThat(entry.arrivingGuestName()).isEqualTo("John Smith");
        assertThat(entry.arrivingBookingSource()).isEqualTo(BookingSource.ONLINE);
        // Independent of the occupant fields — this room isn't occupied at all.
        assertThat(entry.guestName()).isNull();
        assertThat(entry.currentBookingId()).isNull();
    }

    @Test
    void getBoard_occupiedRoomWithDifferentGuestArrivingToday_populatesBothIndependently() {
        // Same-day turnover: one guest still occupying, a different guest's
        // booking arriving later today — both must be populated at once.
        UUID roomId = UUID.randomUUID();
        Room occupiedRoom = room(roomId, "101", 1, 1, RoomStatus.OCCUPIED);
        Booking occupant = checkedInBooking(roomId);
        Booking arriving = arrivingTodayBooking(roomId);
        when(roomRepository.findAllByOrderByFloorAscPositionAsc()).thenReturn(List.of(occupiedRoom));
        when(bookingRepository.findByStatus(BookingStatus.CHECKED_IN)).thenReturn(List.of(occupant));
        when(bookingRepository.findByStatusAndCheckIn(BookingStatus.CONFIRMED, LocalDate.now()))
                .thenReturn(List.of(arriving));

        List<RoomBoardResponse> board = service.getBoard();

        var entry = board.get(0).rooms().get(0);
        assertThat(entry.currentBookingId()).isEqualTo(occupant.getId());
        assertThat(entry.guestName()).isEqualTo("Jane Doe");
        assertThat(entry.arrivingBookingId()).isEqualTo(arriving.getId());
        assertThat(entry.arrivingGuestName()).isEqualTo("John Smith");
    }

    @Test
    void updateStatus_dirtyToVacantClean_allowed() {
        UUID roomId = UUID.randomUUID();
        Room room = room(roomId, "101", 1, 1, RoomStatus.DIRTY);
        Room updated = room(roomId, "101", 1, 1, RoomStatus.VACANT_CLEAN);
        when(roomRepository.findById(roomId)).thenReturn(Optional.of(room)).thenReturn(Optional.of(updated));
        when(roomRepository.updateStatusIfCurrent(roomId, RoomStatus.VACANT_CLEAN, RoomStatus.DIRTY)).thenReturn(1);

        Room result = service.updateStatus(roomId, RoomStatus.VACANT_CLEAN);

        assertThat(result.getStatus()).isEqualTo(RoomStatus.VACANT_CLEAN);
    }

    @Test
    void updateStatus_dirtyToMaintenance_allowed() {
        UUID roomId = UUID.randomUUID();
        Room room = room(roomId, "101", 1, 1, RoomStatus.DIRTY);
        Room updated = room(roomId, "101", 1, 1, RoomStatus.MAINTENANCE);
        when(roomRepository.findById(roomId)).thenReturn(Optional.of(room)).thenReturn(Optional.of(updated));
        when(roomRepository.updateStatusIfCurrent(roomId, RoomStatus.MAINTENANCE, RoomStatus.DIRTY)).thenReturn(1);

        Room result = service.updateStatus(roomId, RoomStatus.MAINTENANCE);

        assertThat(result.getStatus()).isEqualTo(RoomStatus.MAINTENANCE);
    }

    @Test
    void updateStatus_vacantCleanToMaintenance_allowed() {
        UUID roomId = UUID.randomUUID();
        Room room = room(roomId, "101", 1, 1, RoomStatus.VACANT_CLEAN);
        Room updated = room(roomId, "101", 1, 1, RoomStatus.MAINTENANCE);
        when(roomRepository.findById(roomId)).thenReturn(Optional.of(room)).thenReturn(Optional.of(updated));
        when(roomRepository.updateStatusIfCurrent(roomId, RoomStatus.MAINTENANCE, RoomStatus.VACANT_CLEAN)).thenReturn(1);

        Room result = service.updateStatus(roomId, RoomStatus.MAINTENANCE);

        assertThat(result.getStatus()).isEqualTo(RoomStatus.MAINTENANCE);
    }

    @Test
    void updateStatus_vacantCleanToDirty_allowed() {
        UUID roomId = UUID.randomUUID();
        Room room = room(roomId, "101", 1, 1, RoomStatus.VACANT_CLEAN);
        Room updated = room(roomId, "101", 1, 1, RoomStatus.DIRTY);
        when(roomRepository.findById(roomId)).thenReturn(Optional.of(room)).thenReturn(Optional.of(updated));
        when(roomRepository.updateStatusIfCurrent(roomId, RoomStatus.DIRTY, RoomStatus.VACANT_CLEAN)).thenReturn(1);

        assertThat(service.updateStatus(roomId, RoomStatus.DIRTY).getStatus()).isEqualTo(RoomStatus.DIRTY);
    }

    @Test
    void updateStatus_maintenanceToDirty_allowed() {
        UUID roomId = UUID.randomUUID();
        Room room = room(roomId, "101", 1, 1, RoomStatus.MAINTENANCE);
        Room updated = room(roomId, "101", 1, 1, RoomStatus.DIRTY);
        when(roomRepository.findById(roomId)).thenReturn(Optional.of(room)).thenReturn(Optional.of(updated));
        when(roomRepository.updateStatusIfCurrent(roomId, RoomStatus.DIRTY, RoomStatus.MAINTENANCE)).thenReturn(1);

        assertThat(service.updateStatus(roomId, RoomStatus.DIRTY).getStatus()).isEqualTo(RoomStatus.DIRTY);
    }

    @Test
    void updateStatus_maintenanceToVacantClean_allowed() {
        UUID roomId = UUID.randomUUID();
        Room room = room(roomId, "101", 1, 1, RoomStatus.MAINTENANCE);
        Room updated = room(roomId, "101", 1, 1, RoomStatus.VACANT_CLEAN);
        when(roomRepository.findById(roomId)).thenReturn(Optional.of(room)).thenReturn(Optional.of(updated));
        when(roomRepository.updateStatusIfCurrent(roomId, RoomStatus.VACANT_CLEAN, RoomStatus.MAINTENANCE)).thenReturn(1);

        Room result = service.updateStatus(roomId, RoomStatus.VACANT_CLEAN);

        assertThat(result.getStatus()).isEqualTo(RoomStatus.VACANT_CLEAN);
    }

    @Test
    void updateStatus_toOccupied_alwaysRejected() {
        UUID roomId = UUID.randomUUID();
        Room room = room(roomId, "101", 1, 1, RoomStatus.VACANT_CLEAN);
        when(roomRepository.findById(roomId)).thenReturn(Optional.of(room));

        assertThatThrownBy(() -> service.updateStatus(roomId, RoomStatus.OCCUPIED))
                .isInstanceOf(InvalidRoomStatusTransitionException.class);

        verify(roomRepository, never()).updateStatusIfCurrent(any(), any(), any());
    }

    @ParameterizedTest
    @EnumSource(RoomStatus.class)
    void updateStatus_fromOccupied_alwaysRejected(RoomStatus target) {
        UUID roomId = UUID.randomUUID();
        Room room = room(roomId, "101", 1, 1, RoomStatus.OCCUPIED);
        when(roomRepository.findById(roomId)).thenReturn(Optional.of(room));

        assertThatThrownBy(() -> service.updateStatus(roomId, target))
                .isInstanceOf(InvalidRoomStatusTransitionException.class);

        verify(roomRepository, never()).updateStatusIfCurrent(any(), any(), any());
    }

    @Test
    void updateStatus_sameStatus_rejected() {
        UUID roomId = UUID.randomUUID();
        Room room = room(roomId, "101", 1, 1, RoomStatus.VACANT_CLEAN);
        when(roomRepository.findById(roomId)).thenReturn(Optional.of(room));

        assertThatThrownBy(() -> service.updateStatus(roomId, RoomStatus.VACANT_CLEAN))
                .isInstanceOf(InvalidRoomStatusTransitionException.class);

        verify(roomRepository, never()).updateStatusIfCurrent(any(), any(), any());
    }

    @Test
    void updateStatus_lostRace_rejected() {
        UUID roomId = UUID.randomUUID();
        Room room = room(roomId, "101", 1, 1, RoomStatus.DIRTY);
        when(roomRepository.findById(roomId)).thenReturn(Optional.of(room));
        when(roomRepository.updateStatusIfCurrent(roomId, RoomStatus.VACANT_CLEAN, RoomStatus.DIRTY)).thenReturn(0);

        assertThatThrownBy(() -> service.updateStatus(roomId, RoomStatus.VACANT_CLEAN))
                .isInstanceOf(InvalidRoomStatusTransitionException.class);
    }

    @Test
    void updateStatus_roomNotFound_throws() {
        UUID roomId = UUID.randomUUID();
        when(roomRepository.findById(roomId)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.updateStatus(roomId, RoomStatus.VACANT_CLEAN))
                .isInstanceOf(RoomNotFoundException.class);
    }
}
