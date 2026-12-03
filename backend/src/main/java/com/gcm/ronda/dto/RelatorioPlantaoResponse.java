package com.gcm.ronda.dto;

import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;

public record RelatorioPlantaoResponse(
    UUID plantaoId,
    String prefixoViatura,
    String tipoViatura,
    String guarnicao,
    OffsetDateTime abertoEm,
    OffsetDateTime fechadoEm,
    double kmInicial,
    double kmFinal,
    double kmPercorridos,
    double nivelCombustivelInicial,
    double nivelCombustivelFinal,
    double totalLitrosAbastecidos,
    Double consumoMedioKmPorLitro,
    int totalOrgaosAtendidos,
    List<VisitaResumo> visitas
) {
  public record VisitaResumo(
      UUID visitaId,
      String orgaoNome,
      String categoria,
      OffsetDateTime entradaEm,
      OffsetDateTime saidaEm,
      Integer duracaoSegundos
  ) {}
}
