package com.minhascontasdb.service;

import java.time.Instant;
import java.time.LocalDate;
import java.util.UUID;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

// Pedido de logs de um usuário que o intra repassou à API: serve só para a API saber o que está pendente para cada um.
// As datas são datas locais (como os nomes dos arquivos de log do cliente), não instantes
@Entity
@Table(name = "log_requests")
public class LogRequest {

  @Id
  @Column(name = "request_id", nullable = false)
  private UUID requestId;

  @Column(name = "user_id", nullable = false)
  private Long userId;

  @Column(name = "from_date", nullable = false)
  private LocalDate fromDate;

  @Column(name = "to_date", nullable = false)
  private LocalDate toDate;

  @Column(name = "created_at", nullable = false)
  private Instant createdAt;

  @Column(name = "expires_at", nullable = false)
  private Instant expiresAt;

  @Column(name = "completed_at")
  private Instant completedAt;

  public LogRequest() {
  }

  public LogRequest(UUID requestId, Long userId, LocalDate fromDate, LocalDate toDate, Instant createdAt, Instant expiresAt) {
    this.requestId = requestId;
    this.userId = userId;
    this.fromDate = fromDate;
    this.toDate = toDate;
    this.createdAt = createdAt;
    this.expiresAt = expiresAt;
  }

  public UUID getRequestId() {
    return requestId;
  }

  public Long getUserId() {
    return userId;
  }

  public LocalDate getFromDate() {
    return fromDate;
  }

  public LocalDate getToDate() {
    return toDate;
  }

  public Instant getCreatedAt() {
    return createdAt;
  }

  public Instant getExpiresAt() {
    return expiresAt;
  }

  public Instant getCompletedAt() {
    return completedAt;
  }

  public void markCompleted(Instant now) {
    if (completedAt == null)
      completedAt = now;
  }
}
