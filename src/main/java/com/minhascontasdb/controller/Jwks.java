package com.minhascontasdb.controller;

import java.util.concurrent.TimeUnit;

import org.springframework.http.CacheControl;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

import com.minhascontasdb.service.JwtService;

// Chave pública que valida os access tokens. É pública de propósito (sem login): outros serviços a usam para validar o token
// sem precisar de nenhum segredo. O cache de 1 min significa que, depois de trocar a JWT_PRIVATE_KEY, quem guarda o JWKS pode
// rejeitar os tokens novos até a cópia vencer (não há rotação: só uma chave é publicada)
@RestController
public class Jwks {
  private final JwtService jwtService;

  public Jwks(JwtService jwtService) {
    this.jwtService = jwtService;
  }

  // Sem "produces": o Content-Type fixo vale para qualquer Accept (um cliente ou proxy com Accept estranho não recebe 406)
  @GetMapping(JwtService.JWKS_PATH)
  public ResponseEntity<String> keys() {
    return ResponseEntity.ok()
        .contentType(MediaType.APPLICATION_JSON)
        .cacheControl(CacheControl.maxAge(1, TimeUnit.MINUTES).cachePublic())
        .body(jwtService.jwks());
  }
}
