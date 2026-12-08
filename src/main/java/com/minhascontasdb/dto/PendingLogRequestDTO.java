package com.minhascontasdb.dto;

import java.time.Instant;
import java.time.LocalDate;
import java.util.UUID;

import com.minhascontasdb.service.LogRequestService;

// Resposta de GET /log-requests/pending: o que o cliente precisa para enviar os logs direto ao intra
// (POST uploadUrl com "Authorization: Bearer <ticket>"; o ticket vale poucos minutos e só para este pedido)
public record PendingLogRequestDTO(UUID requestId, LocalDate from, LocalDate to, Instant expiresAt, String uploadUrl, String ticket,
    Instant ticketExpiresAt) {
  public PendingLogRequestDTO(LogRequestService.Pending pending) {
    this(pending.request().getRequestId(), pending.request().getFromDate(), pending.request().getToDate(),
        pending.request().getExpiresAt(), pending.uploadUrl(), pending.ticket().value(), pending.ticket().expiresAt());
  }
}
