package com.creditcard.booking.service;

import com.creditcard.booking.domain.Room;
import com.creditcard.booking.exception.InvalidDateRangeException;
import com.creditcard.booking.repository.RoomRepository;
import org.springframework.stereotype.Service;

import java.time.LocalDate;
import java.util.List;

@Service
public class RoomAvailabilityService {

    private final RoomRepository roomRepository;

    public RoomAvailabilityService(RoomRepository roomRepository) {
        this.roomRepository = roomRepository;
    }

    /** Rooms with no booking overlapping [checkIn, checkOut) whose status allows a booking for that
     *  check-in (see RoomBookingRules: today needs VACANT_CLEAN, a later date only excludes MAINTENANCE). */
    public List<Room> findAvailable(LocalDate checkIn, LocalDate checkOut) {
        if (!checkOut.isAfter(checkIn)) {
            throw new InvalidDateRangeException(checkIn, checkOut);
        }
        LocalDate today = LocalDate.now();
        return roomRepository.findWithoutBookingsBetween(checkIn, checkOut).stream()
                .filter(room -> RoomBookingRules.isBookable(room, checkIn, today))
                .toList();
    }
}
