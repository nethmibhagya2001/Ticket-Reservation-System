package com.example.ticketreservation.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.Optional;

import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.security.crypto.password.PasswordEncoder;

import com.example.ticketreservation.exception.ApiException;
import com.example.ticketreservation.model.AppUser;
import com.example.ticketreservation.model.ReservationStatus;
import com.example.ticketreservation.repository.EventRepository;
import com.example.ticketreservation.repository.ReservationRepository;
import com.example.ticketreservation.repository.UserRepository;

class AdminServiceTest {

	@Test
	void adminCannotDeleteTheirOwnAccount() {
		UserRepository userRepository = mock(UserRepository.class);
		EventRepository eventRepository = mock(EventRepository.class);
		ReservationRepository reservationRepository = mock(ReservationRepository.class);
		AdminService service = new AdminService(
				userRepository,
				eventRepository,
				reservationRepository,
				mock(PasswordEncoder.class));
		AppUser admin = AppUser.builder()
				.id("admin-id")
				.username("admin")
				.build();
		when(userRepository.findById("admin-id")).thenReturn(Optional.of(admin));

		ApiException exception = assertThrows(
				ApiException.class,
				() -> service.deleteUser("admin-id", "admin"));

		assertEquals(HttpStatus.CONFLICT, exception.getStatus());
		verify(userRepository, never()).delete(admin);
	}

	@Test
	void userWithConfirmedReservationsCannotBeDeleted() {
		UserRepository userRepository = mock(UserRepository.class);
		EventRepository eventRepository = mock(EventRepository.class);
		ReservationRepository reservationRepository = mock(ReservationRepository.class);
		AdminService service = new AdminService(
				userRepository,
				eventRepository,
				reservationRepository,
				mock(PasswordEncoder.class));
		AppUser customer = AppUser.builder()
				.id("customer-id")
				.username("customer")
				.build();
		when(userRepository.findById("customer-id")).thenReturn(Optional.of(customer));
		when(reservationRepository.existsByCustomerIdAndStatus(
				"customer-id",
				ReservationStatus.CONFIRMED)).thenReturn(true);

		ApiException exception = assertThrows(
				ApiException.class,
				() -> service.deleteUser("customer-id", "admin"));

		assertEquals(HttpStatus.CONFLICT, exception.getStatus());
		verify(userRepository, never()).delete(customer);
	}
}
