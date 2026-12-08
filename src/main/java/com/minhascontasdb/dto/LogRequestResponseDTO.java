package com.minhascontasdb.dto;

import java.time.Instant;
import java.time.LocalDate;
import java.util.UUID;

import com.minhascontasdb.service.LogRequest;

public record LogRequestResponseDTO(UUID requestId, Long userId, LocalDate from, LocalDate to, Instant createdAt, Instant expiresAt,
    Instant completedAt) {
  public LogRequestResponseDTO(LogRequest request) {
    this(request.getRequestId(), request.getUserId(), request.getFromDate(), request.getToDate(), request.getCreatedAt(),
        request.getExpiresAt(), request.getCompletedAt());
  }
}
