package com.example.ticketreservation.controller;

import java.util.List;

import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import com.example.ticketreservation.dto.AdminUserUpdateRequest;
import com.example.ticketreservation.dto.StatsResponse;
import com.example.ticketreservation.dto.UserResponse;
import com.example.ticketreservation.service.AdminService;
import com.example.ticketreservation.service.AuthService;

import jakarta.validation.Valid;

@RestController
@RequestMapping("/api/admin")
@PreAuthorize("hasRole('ADMIN')")
public class AdminController {

	private final AuthService authService;
	private final AdminService adminService;

	public AdminController(AuthService authService, AdminService adminService) {
		this.authService = authService;
		this.adminService = adminService;
	}

	@GetMapping("/users")
	public ResponseEntity<List<UserResponse>> getUsers() {
		return ResponseEntity.ok(authService.getAllUsers());
	}

	@PutMapping("/users/{id}")
	public ResponseEntity<UserResponse> updateUser(
			@PathVariable String id,
			@Valid @RequestBody AdminUserUpdateRequest request) {
		return ResponseEntity.ok(adminService.updateUser(id, request));
	}

	@DeleteMapping("/users/{id}")
	public ResponseEntity<Void> deleteUser(
			@PathVariable String id,
			Authentication authentication) {
		adminService.deleteUser(id, authentication.getName());
		return ResponseEntity.status(HttpStatus.NO_CONTENT).build();
	}

	@GetMapping("/stats")
	public ResponseEntity<StatsResponse> getStats() {
		return ResponseEntity.ok(adminService.getStats());
	}
}
