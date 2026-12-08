package com.minhascontasdb.dto;

import java.time.Instant;
import java.time.LocalDate;
import java.util.UUID;

// Corpo de POST /internal/log-requests (o intra avisa que há um pedido de logs para o usuário)
public record LogRequestRegisterDTO(UUID requestId, Long userId, LocalDate from, LocalDate to, Instant expiresAt) {
}
