package com.example.ticketreservation.service;

import org.springframework.stereotype.Service;
import org.springframework.security.crypto.password.PasswordEncoder;

import com.example.ticketreservation.dto.AdminUserUpdateRequest;
import com.example.ticketreservation.dto.StatsResponse;
import com.example.ticketreservation.dto.UserResponse;
import com.example.ticketreservation.exception.ApiException;
import com.example.ticketreservation.model.AppUser;
import com.example.ticketreservation.model.ReservationStatus;
import com.example.ticketreservation.repository.EventRepository;
import com.example.ticketreservation.repository.ReservationRepository;
import com.example.ticketreservation.repository.UserRepository;

@Service
public class AdminService {

	private final UserRepository userRepository;
	private final EventRepository eventRepository;
	private final ReservationRepository reservationRepository;
	private final PasswordEncoder passwordEncoder;

	public AdminService(
			UserRepository userRepository,
			EventRepository eventRepository,
			ReservationRepository reservationRepository,
			PasswordEncoder passwordEncoder) {
		this.userRepository = userRepository;
		this.eventRepository = eventRepository;
		this.reservationRepository = reservationRepository;
		this.passwordEncoder = passwordEncoder;
	}

	public UserResponse updateUser(String userId, AdminUserUpdateRequest request) {
		AppUser user = userRepository.findById(userId)
				.orElseThrow(() -> ApiException.notFound("User not found"));
		user.setFullName(request.fullName());
		user.setRole(request.role());
		if (request.password() != null) {
			user.setPasswordHash(passwordEncoder.encode(request.password()));
		}
		AppUser savedUser = userRepository.save(user);
		return toUserResponse(savedUser);
	}

	public void deleteUser(String userId, String currentUsername) {
		AppUser user = userRepository.findById(userId)
				.orElseThrow(() -> ApiException.notFound("User not found"));
		if (user.getUsername().equals(currentUsername)) {
			throw ApiException.conflict("You cannot delete your own account");
		}
		if (reservationRepository.existsByCustomerIdAndStatus(
				userId,
				ReservationStatus.CONFIRMED)) {
			throw ApiException.conflict("Cannot delete a user with confirmed reservations");
		}
		userRepository.delete(user);
	}

	public StatsResponse getStats() {
		var confirmedReservations = reservationRepository.findAll().stream()
				.filter(reservation -> reservation.getStatus() == ReservationStatus.CONFIRMED)
				.toList();
		long totalTicketsSold = confirmedReservations.stream()
				.mapToLong(reservation -> reservation.getSeats())
				.sum();
		double totalRevenue = confirmedReservations.stream()
				.mapToDouble(reservation -> reservation.getTotalAmount())
				.sum();

		return new StatsResponse(
				userRepository.count(),
				eventRepository.count(),
				totalTicketsSold,
				totalRevenue);
	}

	private UserResponse toUserResponse(AppUser user) {
		return new UserResponse(
				user.getId(),
				user.getUsername(),
				user.getFullName(),
				user.getRole());
	}
}
