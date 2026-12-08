package com.minhascontasdb.controller;

import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import com.minhascontasdb.dto.AuthUser;
import com.minhascontasdb.dto.PendingLogRequestDTO;
import com.minhascontasdb.service.LogRequestService;

// O cliente logado pergunta se há um pedido de logs para ele. Cada usuário só vê os pedidos dele (a consulta é pelo id do token)
@RestController
@RequestMapping("/log-requests")
public class LogRequests {
  private final LogRequestService logRequests;

  public LogRequests(LogRequestService logRequests) {
    this.logRequests = logRequests;
  }

  // 200 com o pedido pendente mais antigo (e um ticket novo a cada chamada) ou 204 se não há nenhum
  @GetMapping("/pending")
  public ResponseEntity<PendingLogRequestDTO> pending(@AuthenticationPrincipal AuthUser session) {
    return logRequests.pendingFor(session.id())
        .map(pending -> ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(new PendingLogRequestDTO(pending)))
        .orElseGet(() -> ResponseEntity.noContent().build());
  }
}
