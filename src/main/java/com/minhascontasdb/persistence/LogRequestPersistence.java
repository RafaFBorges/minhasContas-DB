package com.minhascontasdb.persistence;

import java.time.Instant;
import java.time.LocalDate;
import java.util.Optional;
import java.util.UUID;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

import com.minhascontasdb.service.LogRequest;

@Repository
public interface LogRequestPersistence extends JpaRepository<LogRequest, UUID> {
  // O pedido pendente mais antigo do usuário (não concluído e não vencido)
  Optional<LogRequest> findFirstByUserIdAndCompletedAtIsNullAndExpiresAtAfterOrderByCreatedAtAsc(Long userId, Instant now);

  // Insere só se o id ainda não existe e devolve quantas linhas entraram (0 = outra chamada registrou o mesmo id antes). Não usar o
  // save: com id atribuído ele faz merge, e uma corrida entre duas chamadas sobrescreveria os dados da primeira
  @Modifying
  @Transactional
  @Query(value = "insert into log_requests (request_id, user_id, from_date, to_date, created_at, expires_at) "
      + "values (:id, :userId, :fromDate, :toDate, :createdAt, :expiresAt) on conflict (request_id) do nothing", nativeQuery = true)
  int insertIfAbsent(@Param("id") UUID id, @Param("userId") Long userId, @Param("fromDate") LocalDate fromDate,
      @Param("toDate") LocalDate toDate, @Param("createdAt") Instant createdAt, @Param("expiresAt") Instant expiresAt);

  // Limpeza: o que venceu há tempo suficiente (concluído ou não)
  @Modifying
  @Transactional
  @Query("delete from LogRequest r where r.expiresAt < :before")
  int deleteExpiredBefore(@Param("before") Instant before);
}
