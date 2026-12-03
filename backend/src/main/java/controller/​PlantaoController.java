package com.gcm.ronda.controller;

import com.gcm.ronda.dto.FecharPlantaoRequest;
import com.gcm.ronda.dto.PingGpsRequest;
import com.gcm.ronda.dto.RelatorioPlantaoResponse;
import com.gcm.ronda.service.RondaService;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.Map;
import java.util.UUID;

@RestController
@RequestMapping("/api/plantoes")
public class PlantaoController {

  private final RondaService rondaService;

  public PlantaoController(RondaService rondaService) {
    this.rondaService = rondaService;
  }

  @PostMapping("/{plantaoId}/gps")
  public ResponseEntity> registrarGps(
      @PathVariable UUID plantaoId,
      @RequestBody PingGpsRequest request
  ) {
    return ResponseEntity.ok(rondaService.processarPingGps(plantaoId, request));
  }

  @PostMapping("/{plantaoId}/fechar")
  public ResponseEntity<RelatorioPlantaoResponse> fecharPlantao(
      @PathVariable UUID plantaoId,
      @RequestBody FecharPlantaoRequest request
  ) {
    return ResponseEntity.ok(rondaService.fecharEGerarRelatorio(plantaoId, request));
  }
}
