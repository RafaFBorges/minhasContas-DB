package com.minhascontasdb.controller;

import java.util.UUID;

import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import com.minhascontasdb.dto.LogRequestRegisterDTO;
import com.minhascontasdb.dto.LogRequestResponseDTO;
import com.minhascontasdb.service.LogRequestService;

// Rotas do intra (serviço a serviço): exigem o cabeçalho X-Service-Key, não um token de usuário (veja ServiceKeyFilter)
@RestController
@RequestMapping("/internal/log-requests")
public class InternalLogRequests {
  private final LogRequestService logRequests;

  public InternalLogRequests(LogRequestService logRequests) {
    this.logRequests = logRequests;
  }

  // 201 para um pedido novo; 200 se o mesmo pedido já estava registrado (o intra pode repetir a chamada)
  @PostMapping
  public ResponseEntity<LogRequestResponseDTO> register(@RequestBody LogRequestRegisterDTO dto) {
    LogRequestService.Registration registration = logRequests.register(dto.requestId(), dto.userId(), dto.from(), dto.to(),
        dto.expiresAt());

    return ResponseEntity.status(registration.created() ? HttpStatus.CREATED : HttpStatus.OK)
        .body(new LogRequestResponseDTO(registration.request()));
  }

  // O intra recebeu os arquivos: o pedido deixa de aparecer como pendente. Sempre 204, também para id desconhecido (idempotente: o
  // pedido pode já ter saído da tabela pela limpeza)
  @PostMapping("/{requestId}/complete")
  public ResponseEntity<Void> complete(@PathVariable UUID requestId) {
    logRequests.complete(requestId);

    return ResponseEntity.noContent().build();
  }
}
