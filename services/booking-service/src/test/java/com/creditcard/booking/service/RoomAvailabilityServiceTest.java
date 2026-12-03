package com.creditcard.booking.service;

import com.creditcard.booking.domain.Room;
import com.creditcard.booking.domain.RoomStatus;
import com.creditcard.booking.exception.InvalidDateRangeException;
import com.creditcard.booking.repository.RoomRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.LocalDate;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class RoomAvailabilityServiceTest {

    @Mock
    private RoomRepository roomRepository;

    private RoomAvailabilityService service;

    @BeforeEach
    void setUp() {
        service = new RoomAvailabilityService(roomRepository);
    }

    @Test
    void validRange_delegatesToRepositoryAndReturnsAvailableRooms() {
        LocalDate checkIn = LocalDate.of(2026, 11, 1);
        LocalDate checkOut = LocalDate.of(2026, 11, 3);
        Room room = new Room();
        when(roomRepository.findWithoutBookingsBetween(checkIn, checkOut)).thenReturn(List.of(room));

        List<Room> result = service.findAvailable(checkIn, checkOut);

        assertThat(result).containsExactly(room);
    }

    @Test
    void checkOutEqualsCheckIn_throwsInvalidDateRange() {
        LocalDate date = LocalDate.of(2026, 11, 1);

        assertThatThrownBy(() -> service.findAvailable(date, date))
                .isInstanceOf(InvalidDateRangeException.class);
    }

    @Test
    void checkOutBeforeCheckIn_throwsInvalidDateRange() {
        LocalDate checkIn = LocalDate.of(2026, 11, 3);
        LocalDate checkOut = LocalDate.of(2026, 11, 1);

        assertThatThrownBy(() -> service.findAvailable(checkIn, checkOut))
                .isInstanceOf(InvalidDateRangeException.class);
    }

    private static Room room(String number, RoomStatus status) {
        Room room = new Room();
        room.setRoomNumber(number);
        room.setStatus(status);
        return room;
    }

    @Test
    void checkInToday_onlyVacantCleanRoomsAreOffered() {
        LocalDate today = LocalDate.now();
        LocalDate checkOut = today.plusDays(2);
        Room clean = room("101", RoomStatus.VACANT_CLEAN);
        when(roomRepository.findWithoutBookingsBetween(today, checkOut)).thenReturn(List.of(
                clean, room("102", RoomStatus.DIRTY), room("103", RoomStatus.MAINTENANCE), room("104", RoomStatus.OCCUPIED)));

        assertThat(service.findAvailable(today, checkOut)).containsExactly(clean);
    }

    @Test
    void futureCheckIn_dirtyRoomsAreOffered_maintenanceRoomsAreNot() {
        LocalDate checkIn = LocalDate.now().plusDays(3);
        LocalDate checkOut = checkIn.plusDays(2);
        Room clean = room("101", RoomStatus.VACANT_CLEAN);
        Room dirty = room("102", RoomStatus.DIRTY);
        when(roomRepository.findWithoutBookingsBetween(checkIn, checkOut)).thenReturn(List.of(
                clean, dirty, room("103", RoomStatus.MAINTENANCE)));

        assertThat(service.findAvailable(checkIn, checkOut)).containsExactly(clean, dirty);
    }
}
