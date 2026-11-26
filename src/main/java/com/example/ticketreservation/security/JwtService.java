package com.example.ticketreservation.security;

import java.nio.charset.StandardCharsets;
import java.util.Date;

import javax.crypto.SecretKey;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.security.core.userdetails.UserDetails;
import org.springframework.stereotype.Service;

import com.example.ticketreservation.model.AppUser;

import io.jsonwebtoken.Claims;
import io.jsonwebtoken.Jwts;
import io.jsonwebtoken.SignatureAlgorithm;
import io.jsonwebtoken.security.Keys;

@Service
public class JwtService {

	private final SecretKey signingKey;
	private final long expirationMs;

	public JwtService(
			@Value("${app.jwt.secret}") String secret,
			@Value("${app.jwt.expiration-ms}") long expirationMs) {
		if (expirationMs <= 0) {
			throw new IllegalArgumentException("app.jwt.expiration-ms must be greater than zero");
		}
		if (secret == null || secret.isBlank()) {
			throw new IllegalArgumentException("Set JWT_SECRET before starting the application");
		}
		byte[] secretBytes = secret.getBytes(StandardCharsets.UTF_8);
		if (secretBytes.length < 48) {
			throw new IllegalArgumentException("JWT_SECRET must be at least 48 UTF-8 bytes for HS384");
		}
		if (secretBytes.length > 63) {
			throw new IllegalArgumentException("JWT_SECRET must not exceed 63 UTF-8 bytes");
		}
		this.signingKey = Keys.hmacShaKeyFor(secretBytes);
		this.expirationMs = expirationMs;
	}

	public String generateToken(AppUser user) {
		Date issuedAt = new Date();
		Date expiration = new Date(issuedAt.getTime() + expirationMs);

		return Jwts.builder()
				.setSubject(user.getUsername())
				.claim("role", user.getRole().name())
				.setIssuedAt(issuedAt)
				.setExpiration(expiration)
				.signWith(signingKey, SignatureAlgorithm.HS384)
				.compact();
	}

	public String extractUsername(String token) {
		return extractClaims(token).getSubject();
	}

	public boolean isTokenValid(String token, UserDetails userDetails) {
		Claims claims = extractClaims(token);
		Date expiration = claims.getExpiration();
		return userDetails.getUsername().equals(claims.getSubject())
				&& expiration != null
				&& expiration.after(new Date());
	}

	public long getExpirationMs() {
		return expirationMs;
	}

	private Claims extractClaims(String token) {
		return Jwts.parserBuilder()
				.setSigningKey(signingKey)
				.build()
				.parseClaimsJws(token)
				.getBody();
	}
}
