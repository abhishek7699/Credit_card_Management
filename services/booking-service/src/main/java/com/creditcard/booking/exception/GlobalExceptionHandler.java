package com.creditcard.booking.exception;

import com.fasterxml.jackson.databind.exc.InvalidFormatException;
import org.springframework.http.HttpStatus;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.validation.FieldError;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestControllerAdvice;

import java.util.HashMap;
import java.util.Map;

@RestControllerAdvice
public class GlobalExceptionHandler {

    @ExceptionHandler(MethodArgumentNotValidException.class)
    @ResponseStatus(HttpStatus.BAD_REQUEST)
    public Map<String, Object> handleValidation(MethodArgumentNotValidException ex) {
        Map<String, Object> errors = new HashMap<>();
        for (FieldError fe : ex.getBindingResult().getFieldErrors()) {
            errors.put(fe.getField(), fe.getDefaultMessage());
        }
        return errors;
    }

    @ExceptionHandler(GuestIdentityException.class)
    @ResponseStatus(HttpStatus.BAD_REQUEST)
    public Map<String, String> handleGuestIdentity(GuestIdentityException ex) {
        return Map.of(ex.getField(), ex.getMessage());
    }

    /** A body that is not valid JSON for the request (e.g. dateOfBirth "abc"). Names the field but
     *  never echoes the submitted value, which may be a date of birth. */
    @ExceptionHandler(HttpMessageNotReadableException.class)
    @ResponseStatus(HttpStatus.BAD_REQUEST)
    public Map<String, String> handleUnreadable(HttpMessageNotReadableException ex) {
        if (ex.getCause() instanceof InvalidFormatException ife && !ife.getPath().isEmpty()) {
            String field = ife.getPath().get(ife.getPath().size() - 1).getFieldName();
            if (field != null) {
                return Map.of(field, "Invalid value");
            }
        }
        return Map.of("error", "Malformed request body");
    }

    @ExceptionHandler(InvalidDateRangeException.class)
    @ResponseStatus(HttpStatus.BAD_REQUEST)
    public Map<String, String> handleInvalidDateRange(InvalidDateRangeException ex) {
        return Map.of("error", ex.getMessage());
    }

    @ExceptionHandler(BookingWindowException.class)
    @ResponseStatus(HttpStatus.BAD_REQUEST)
    public Map<String, String> handleBookingWindow(BookingWindowException ex) {
        return Map.of("error", ex.getMessage());
    }

    @ExceptionHandler(CardRequiredException.class)
    @ResponseStatus(HttpStatus.BAD_REQUEST)
    public Map<String, String> handleCardRequired(CardRequiredException ex) {
        return Map.of("error", ex.getMessage());
    }

    @ExceptionHandler(CardNotVerifiedException.class)
    @ResponseStatus(HttpStatus.UNPROCESSABLE_ENTITY)
    public Map<String, String> handleCardNotVerified(CardNotVerifiedException ex) {
        return Map.of("error", ex.getMessage());
    }

    @ExceptionHandler(CardValidationUnavailableException.class)
    @ResponseStatus(HttpStatus.SERVICE_UNAVAILABLE)
    public Map<String, String> handleCardValidationUnavailable(CardValidationUnavailableException ex) {
        return Map.of("error", ex.getMessage());
    }

    @ExceptionHandler(InvalidIdempotencyKeyException.class)
    @ResponseStatus(HttpStatus.BAD_REQUEST)
    public Map<String, String> handleInvalidIdempotencyKey(InvalidIdempotencyKeyException ex) {
        return Map.of("error", ex.getMessage());
    }

    @ExceptionHandler(RoomNotFoundException.class)
    @ResponseStatus(HttpStatus.NOT_FOUND)
    public Map<String, String> handleRoomNotFound(RoomNotFoundException ex) {
        return Map.of("error", ex.getMessage());
    }

    @ExceptionHandler(BillNotFoundException.class)
    @ResponseStatus(HttpStatus.NOT_FOUND)
    public Map<String, String> handleBillNotFound(BillNotFoundException ex) {
        return Map.of("error", ex.getMessage());
    }

    @ExceptionHandler(BookingNotFoundException.class)
    @ResponseStatus(HttpStatus.NOT_FOUND)
    public Map<String, String> handleBookingNotFound(BookingNotFoundException ex) {
        return Map.of("error", ex.getMessage());
    }

    @ExceptionHandler(RoomUnavailableException.class)
    @ResponseStatus(HttpStatus.CONFLICT)
    public Map<String, String> handleRoomUnavailable(RoomUnavailableException ex) {
        return Map.of("error", ex.getMessage());
    }

    @ExceptionHandler(RoomNotBookableException.class)
    @ResponseStatus(HttpStatus.CONFLICT)
    public Map<String, String> handleRoomNotBookable(RoomNotBookableException ex) {
        return Map.of("error", ex.getMessage());
    }

    @ExceptionHandler(InvalidBookingStateException.class)
    @ResponseStatus(HttpStatus.CONFLICT)
    public Map<String, String> handleInvalidBookingState(InvalidBookingStateException ex) {
        return Map.of("error", ex.getMessage());
    }

    @ExceptionHandler(InvalidRoomStatusTransitionException.class)
    @ResponseStatus(HttpStatus.CONFLICT)
    public Map<String, String> handleInvalidRoomStatusTransition(InvalidRoomStatusTransitionException ex) {
        return Map.of("error", ex.getMessage());
    }
}
