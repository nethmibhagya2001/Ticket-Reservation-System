package com.example.ticketreservation.service;

import java.time.LocalDateTime;
import java.util.HexFormat;
import java.util.List;
import java.util.concurrent.ThreadLocalRandom;

import org.springframework.stereotype.Service;

import org.springframework.dao.DuplicateKeyException;
import org.springframework.data.mongodb.core.FindAndModifyOptions;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.data.mongodb.core.query.Update;

import com.mongodb.client.result.UpdateResult;

import com.example.ticketreservation.dto.ReservationRequest;
import com.example.ticketreservation.dto.ReservationResponse;
import com.example.ticketreservation.exception.ApiException;
import com.example.ticketreservation.model.AppUser;
import com.example.ticketreservation.model.Event;
import com.example.ticketreservation.model.Reservation;
import com.example.ticketreservation.model.ReservationStatus;
import com.example.ticketreservation.model.Role;
import com.example.ticketreservation.repository.EventRepository;
import com.example.ticketreservation.repository.ReservationRepository;
import com.example.ticketreservation.repository.UserRepository;

@Service
public class ReservationService {

	private static final int RESERVATION_CODE_ATTEMPTS = 10;

	private final UserRepository userRepository;
	private final EventRepository eventRepository;
	private final ReservationRepository reservationRepository;
	private final EventService eventService;
	private final MongoTemplate mongoTemplate;

	public ReservationService(
			UserRepository userRepository,
			EventRepository eventRepository,
			ReservationRepository reservationRepository,
			EventService eventService,
			MongoTemplate mongoTemplate) {
		this.userRepository = userRepository;
		this.eventRepository = eventRepository;
		this.reservationRepository = reservationRepository;
		this.eventService = eventService;
		this.mongoTemplate = mongoTemplate;
	}

	public ReservationResponse createReservation(
			ReservationRequest request,
			String customerUsername) {
		AppUser customer = userRepository.findByUsername(customerUsername)
				.orElseThrow(() -> ApiException.notFound("Customer not found"));
		String reservationCode = generateUniqueReservationCode();
		Event event = eventService.reserveSeatsAtomically(request.eventId(), request.seats());

		Reservation reservation = Reservation.builder()
				.reservationCode(reservationCode)
				.eventId(event.getId())
				.customerId(customer.getId())
				.customerUsername(customer.getUsername())
				.seats(request.seats())
				.totalAmount(event.getTicketPrice() * request.seats())
				.status(ReservationStatus.CONFIRMED)
				.createdAt(LocalDateTime.now())
				.build();
		Reservation savedReservation;
		try {
			savedReservation = reservationRepository.save(reservation);
		} catch (DuplicateKeyException saveFailure) {
			releaseSeatsAfterFailedSave(event.getId(), request.seats(), saveFailure);
			throw ApiException.conflict("Reservation code collision; please retry");
		} catch (RuntimeException saveFailure) {
			releaseSeatsAfterFailedSave(event.getId(), request.seats(), saveFailure);
			throw saveFailure;
		}
		return toReservationResponse(savedReservation);
	}

	public List<ReservationResponse> getMyReservations(String customerUsername) {
		return reservationRepository.findByCustomerUsernameOrderByCreatedAtDesc(customerUsername)
				.stream()
				.map(this::toReservationResponse)
				.toList();
	}

	public List<ReservationResponse> getReservations(String currentUsername, boolean isAdmin) {
		List<Reservation> reservations;
		if (isAdmin) {
			reservations = reservationRepository.findAll();
		} else {
			AppUser currentUser = userRepository.findByUsername(currentUsername)
					.orElseThrow(() -> ApiException.notFound("User not found"));
			if (currentUser.getRole() != Role.ORGANIZER) {
				throw ApiException.forbidden("Only admins and organizers can list these reservations");
			}

			List<String> eventIds = eventRepository.findByOrganizerUsername(currentUsername).stream()
					.map(event -> event.getId())
					.toList();
			reservations = eventIds.isEmpty()
					? List.of()
					: reservationRepository.findByEventIdIn(eventIds);
		}
		return reservations.stream().map(this::toReservationResponse).toList();
	}

	public ReservationResponse updateReservation(
			String reservationId,
			int seats,
			String currentUsername,
			boolean isAdmin) {
		Reservation current = findReservationForUpdate(reservationId, currentUsername, isAdmin);
		if (current.getStatus() != ReservationStatus.CONFIRMED) {
			throw ApiException.conflict("Only confirmed reservations can be updated");
		}

		Reservation locked = lockConfirmedReservation(reservationId);
		if (locked == null) {
			throw ApiException.conflict("Reservation is being changed; retry the request");
		}

		int previousSeats = locked.getSeats();
		double previousAmount = locked.getTotalAmount();
		int seatDelta = seats - previousSeats;
		boolean inventoryChanged = false;
		boolean reservationChanged = false;
		try {
			if (seatDelta == 0) {
				ReservationResponse response = toReservationResponse(locked);
				unlockReservation(reservationId);
				return response;
			}

			Event event = eventRepository.findById(locked.getEventId())
					.orElseThrow(() -> ApiException.notFound("Event not found"));
			if (seatDelta > 0) {
				eventService.reserveSeatsAtomically(locked.getEventId(), seatDelta);
				inventoryChanged = true;
			}

			Query reservationQuery = Query.query(Criteria.where("_id").is(reservationId)
					.and("status").is(ReservationStatus.CONFIRMED)
					.and("processing").is(true)
					.and("seats").is(previousSeats));
			Reservation updated = mongoTemplate.findAndModify(
					reservationQuery,
					new Update()
							.set("seats", seats)
							.set("totalAmount", event.getTicketPrice() * seats),
					FindAndModifyOptions.options().returnNew(true),
					Reservation.class);
			if (updated == null) {
				throw ApiException.conflict("Reservation changed while it was being updated; retry the request");
			}
			reservationChanged = true;

			if (seatDelta < 0) {
				eventService.releaseSeatsAtomically(locked.getEventId(), -seatDelta);
				inventoryChanged = true;
			}
			ReservationResponse response = toReservationResponse(updated);
			unlockReservation(reservationId);
			return response;
		} catch (RuntimeException failure) {
			if (reservationChanged) {
				try {
					restoreReservation(reservationId, previousSeats, previousAmount);
				} catch (RuntimeException restoreFailure) {
					failure.addSuppressed(restoreFailure);
				}
			}
			if (inventoryChanged) {
				try {
					if (seatDelta > 0) {
						eventService.releaseSeatsAtomically(locked.getEventId(), seatDelta);
					} else {
						eventService.reserveSeatsAtomically(locked.getEventId(), -seatDelta);
					}
				} catch (RuntimeException restoreFailure) {
					failure.addSuppressed(restoreFailure);
				}
			}
			try {
				unlockReservation(reservationId);
			} catch (RuntimeException unlockFailure) {
				failure.addSuppressed(unlockFailure);
			}
			throw failure;
		}
	}

	public ReservationResponse cancelReservation(
			String reservationId,
			String currentUsername,
			boolean isAdmin) {
		Reservation reservation = findReservationForUpdate(reservationId, currentUsername, isAdmin);
		if (reservation.getStatus() == ReservationStatus.CANCELLED) {
			throw ApiException.conflict("Reservation is already cancelled");
		}
		Reservation locked = lockConfirmedReservation(reservationId);
		if (locked == null) {
			throw ApiException.conflict("Reservation is being changed; retry the request");
		}

		Query query = Query.query(Criteria.where("_id").is(reservationId)
				.and("status").is(ReservationStatus.CONFIRMED)
				.and("processing").is(true));
		Reservation cancelledReservation = null;
		boolean seatsReleased = false;
		try {
			cancelledReservation = mongoTemplate.findAndModify(
					query,
					new Update().set("status", ReservationStatus.CANCELLED),
					FindAndModifyOptions.options().returnNew(true),
					Reservation.class);
			if (cancelledReservation == null) {
				throw ApiException.conflict("Reservation is no longer confirmed");
			}
			eventService.releaseSeatsAtomically(
					cancelledReservation.getEventId(),
					cancelledReservation.getSeats());
			seatsReleased = true;
			ReservationResponse response = toReservationResponse(cancelledReservation);
			unlockReservation(reservationId);
			return response;
		} catch (RuntimeException failure) {
			if (seatsReleased) {
				try {
					eventService.reserveSeatsAtomically(
							locked.getEventId(),
							locked.getSeats());
				} catch (RuntimeException restoreFailure) {
					failure.addSuppressed(restoreFailure);
				}
			}
			if (cancelledReservation != null) {
				try {
					mongoTemplate.updateFirst(
							Query.query(Criteria.where("_id").is(reservationId)
									.and("processing").is(true)
									.and("status").is(ReservationStatus.CANCELLED)),
							new Update().set("status", ReservationStatus.CONFIRMED),
							Reservation.class);
				} catch (RuntimeException restoreFailure) {
					failure.addSuppressed(restoreFailure);
				}
			}
			try {
				unlockReservation(reservationId);
			} catch (RuntimeException unlockFailure) {
				failure.addSuppressed(unlockFailure);
			}
			throw failure;
		}
	}

	private Reservation findReservationForUpdate(
			String reservationId,
			String currentUsername,
			boolean isAdmin) {
		Reservation reservation = reservationRepository.findById(reservationId)
				.orElseThrow(() -> ApiException.notFound("Reservation not found"));
		if (!isAdmin && !reservation.getCustomerUsername().equals(currentUsername)) {
			throw ApiException.forbidden("You do not own this reservation");
		}
		return reservation;
	}

	private Reservation lockConfirmedReservation(String reservationId) {
		Query query = Query.query(Criteria.where("_id").is(reservationId)
				.and("status").is(ReservationStatus.CONFIRMED)
				.and("processing").ne(true));
		return mongoTemplate.findAndModify(
				query,
				new Update().set("processing", true),
				FindAndModifyOptions.options().returnNew(true),
				Reservation.class);
	}

	private void restoreReservation(String reservationId, int seats, double totalAmount) {
		UpdateResult result = mongoTemplate.updateFirst(
				Query.query(Criteria.where("_id").is(reservationId)
						.and("status").is(ReservationStatus.CONFIRMED)
						.and("processing").is(true)),
				new Update().set("seats", seats).set("totalAmount", totalAmount),
				Reservation.class);
		if (result.getMatchedCount() == 0) {
			throw ApiException.conflict("Unable to restore the reservation after a failed update");
		}
	}

	private void unlockReservation(String reservationId) {
		UpdateResult result = mongoTemplate.updateFirst(
				Query.query(Criteria.where("_id").is(reservationId)
						.and("processing").is(true)),
				new Update().set("processing", false),
				Reservation.class);
		if (result.getMatchedCount() == 0) {
			throw ApiException.conflict("Reservation update lock was lost; retry the request");
		}
	}

	private String generateUniqueReservationCode() {
		for (int attempt = 0; attempt < RESERVATION_CODE_ATTEMPTS; attempt++) {
			byte[] randomBytes = new byte[4];
			ThreadLocalRandom.current().nextBytes(randomBytes);
			String code = "TKT-" + HexFormat.of().withUpperCase().formatHex(randomBytes);
			if (!reservationRepository.existsByReservationCode(code)) {
				return code;
			}
		}
		throw ApiException.conflict("Unable to generate a unique reservation code");
	}

	private void releaseSeatsAfterFailedSave(String eventId, int seats, RuntimeException failure) {
		try {
			eventService.releaseSeatsAtomically(eventId, seats);
		} catch (RuntimeException releaseFailure) {
			failure.addSuppressed(releaseFailure);
		}
	}

	private ReservationResponse toReservationResponse(Reservation reservation) {
		String eventName = eventRepository.findById(reservation.getEventId())
				.map(event -> event.getName())
				.orElse("Event no longer available");
		return new ReservationResponse(
				reservation.getId(),
				reservation.getReservationCode(),
				reservation.getEventId(),
				eventName,
				reservation.getCustomerUsername(),
				reservation.getSeats(),
				reservation.getTotalAmount(),
				reservation.getStatus(),
				reservation.getCreatedAt());
	}
}
