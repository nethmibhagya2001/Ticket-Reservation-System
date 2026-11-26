package com.example.ticketreservation.dto;

import com.example.ticketreservation.model.Role;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

public record AdminUserUpdateRequest(
		@NotBlank String fullName,
		@NotNull Role role,
		@Size(min = 6) String password) {
}
