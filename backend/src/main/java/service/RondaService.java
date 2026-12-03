package com.gcm.ronda.service;

import com.gcm.ronda.dto.FecharPlantaoRequest;
import com.gcm.ronda.dto.PingGpsRequest;
import com.gcm.ronda.dto.RelatorioPlantaoResponse;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Duration;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;
import java.util.UUID;

@Service
public class RondaService {

  private final NamedParameterJdbcTemplate jdbc;
  private final double precisaoMaximaMetros;
  private final double margemHistereseMetros;

  public RondaService(
      NamedParameterJdbcTemplate jdbc,
      @Value("${ronda.gps.precisao-maxima-metros:50.0}") double precisaoMaximaMetros,
      @Value("${ronda.gps.margem-histerese-metros:15.0}") double margemHistereseMetros
  ) {
    this.jdbc = jdbc;
    this.precisaoMaximaMetros = precisaoMaximaMetros;
    this.margemHistereseMetros = margemHistereseMetros;
  }

  @Transactional
  public Map<String, Object> processarPingGps(UUID plantaoId, PingGpsRequest req) {
    if (req.latitude() < -90 || req.latitude() > 90 || req.longitude() < -180 || req.longitude() > 180) {
      throw new IllegalArgumentException("Coordenadas geográficas inválidas.");
    }

    if (req.accuracyMetros() != null && req.accuracyMetros() > precisaoMaximaMetros) {
      return Map.of(
          "status", "IGNORADO_BAIXA_PRECISAO",
          "accuracyMetros", req.accuracyMetros()
      );
    }

    OffsetDateTime instante = req.registradoEm() != null ? req.registradoEm() : OffsetDateTime.now();

    // 1. Insere posição GPS no PostGIS (ordem: longitude, latitude)
    jdbc.update("""
        insert into public.posicoes_gps (plantao_id, registrado_em, localizacao, velocidade_kmh)
        values (:plantaoId, :registradoEm, ST_SetSRID(ST_MakePoint(:lng, :lat), 4326)::geography, :velocidadeKmh)
        """, new MapSqlParameterSource()
        .addValue("plantaoId", plantaoId)
        .addValue("registradoEm", instante)
        .addValue("lng", req.longitude())
        .addValue("lat", req.latitude())
        .addValue("velocidadeKmh", req.velocidadeKmh()));

    // 2. Busca órgãos próximos dentro do raio + margem de histerese
    List> proximos = jdbc.queryForList("""
        select o.id,
               o.nome,
               o.categoria,
               o.raio_metros,
               ST_Distance(
                 o.localizacao,
                 ST_SetSRID(ST_MakePoint(:lng, :lat), 4326)::geography
               ) as distancia_metros
        from public.orgaos_publicos o
        where o.ativo = true
          and ST_DWithin(
                o.localizacao,
                ST_SetSRID(ST_MakePoint(:lng, :lat), 4326)::geography,
                o.raio_metros + :margemExtra
              )
        order by distancia_metros asc
        limit 1
        """, new MapSqlParameterSource()
        .addValue("lng", req.longitude())
        .addValue("lat", req.latitude())
        .addValue("margemExtra", margemHistereseMetros));

    Map<String, Object> alvo = proximos.isEmpty() ? null : proximos.get(0);

    // 3. Verifica se já existe visita aberta nesse plantão
    List> abertas = jdbc.queryForList("""
        select id, orgao_id, entrada_em
        from public.visitas_orgaos
        where plantao_id = :plantaoId and saida_em is null
        order by entrada_em desc
        limit 1
        """, new MapSqlParameterSource("plantaoId", plantaoId));

    if (!abertas.isEmpty()) {
      UUID visitaAbertaId = (UUID) abertas.get(0).get("id");
      UUID orgaoAbertoId = (UUID) abertas.get(0).get("orgao_id");
      OffsetDateTime entradaEm = abertas.get(0).get("entrada_em") instanceof OffsetDateTime odt
          ? odt
          : ((java.sql.Timestamp) abertas.get(0).get("entrada_em")).toInstant().atOffset(instante.getOffset());

      boolean mesmoOrgaoDentroHisterese = alvo != null
          && orgaoAbertoId.equals(alvo.get("id"))
          && ((Number) alvo.get("distancia_metros")).doubleValue()
              <= (((Number) alvo.get("raio_metros")).doubleValue() + margemHistereseMetros);

      if (!mesmoOrgaoDentroHisterese) {
        int duracao = (int) Math.max(0, Duration.between(entradaEm, instante).getSeconds());
        jdbc.update("""
            update public.visitas_orgaos
            set saida_em = :saidaEm,
                duracao_segundos = :duracao,
                status_deteccao = 'FECHADA'
            where id = :visitaId
            """, new MapSqlParameterSource()
            .addValue("saidaEm", instante)
            .addValue("duracao", duracao)
            .addValue("visitaId", visitaAbertaId));
      }
    }

    // 4. Se não há visita aberta e está dentro do raio exato de entrada, abre visita
    List> agoraAberta = jdbc.queryForList("""
        select id from public.visitas_orgaos
        where plantao_id = :plantaoId and saida_em is null
        limit 1
        """, new MapSqlParameterSource("plantaoId", plantaoId));

    if (agoraAberta.isEmpty() && alvo != null) {
      double dist = ((Number) alvo.get("distancia_metros")).doubleValue();
      double raio = ((Number) alvo.get("raio_metros")).doubleValue();
      if (dist <= raio) {
        UUID novaVisitaId = UUID.randomUUID();
        jdbc.update("""
            insert into public.visitas_orgaos (id, plantao_id, orgao_id, entrada_em, status_deteccao)
            values (:id, :plantaoId, :orgaoId, :entradaEm, 'ABERTA')
            """, new MapSqlParameterSource()
            .addValue("id", novaVisitaId)
            .addValue("plantaoId", plantaoId)
            .addValue("orgaoId", alvo.get("id"))
            .addValue("entradaEm", instante));
      }
    }

    return Map.of(
        "status", "PROCESSADO",
        "orgaoMaisProximo", alvo != null ? alvo.get("nome") : "NENHUM",
        "distanciaMetros", alvo != null ? alvo.get("distancia_metros") : null
    );
  }

  @Transactional
  public RelatorioPlantaoResponse fecharEGerarRelatorio(UUID plantaoId, FecharPlantaoRequest req) {
    Map<String, Object> plantao = jdbc.queryForMap("""
        select p.*, v.prefixo, v.tipo
        from public.plantoes p
        join public.viaturas v on v.id = p.viatura_id
        where p.id = :plantaoId
        """, new MapSqlParameterSource("plantaoId", plantaoId));

    double kmInicial = ((Number) plantao.get("km_inicial")).doubleValue();
    if (req.kmFinal() < kmInicial) {
      throw new IllegalArgumentException("KM final não pode ser menor que o KM inicial.");
    }

    OffsetDateTime fechadoEm = OffsetDateTime.now();

    // Fecha qualquer visita ainda aberta no encerramento
    List> abertas = jdbc.queryForList("""
        select id, entrada_em from public.visitas_orgaos
        where plantao_id = :plantaoId and saida_em is null
        """, new MapSqlParameterSource("plantaoId", plantaoId));

    for (Map<String, Object> v : abertas) {
      UUID visitaId = (UUID) v.get("id");
      OffsetDateTime entrada = ((java.sql.Timestamp) v.get("entrada_em")).toInstant().atOffset(fechadoEm.getOffset());
      int duracao = (int) Math.max(0, Duration.between(entrada, fechadoEm).getSeconds());
      jdbc.update("""
          update public.visitas_orgaos
          set saida_em = :saidaEm, duracao_segundos = :duracao, status_deteccao = 'FECHADA'
          where id = :visitaId
          """, new MapSqlParameterSource()
          .addValue("saidaEm", fechadoEm)
          .addValue("duracao", duracao)
          .addValue("visitaId", visitaId));
    }

    jdbc.update("""
        update public.plantoes
        set fechado_em = :fechadoEm,
            km_final = :kmFinal,
            nivel_combustivel_final = :combFinal,
            status = 'FINALIZADO'
        where id = :plantaoId
        """, new MapSqlParameterSource()
        .addValue("fechadoEm", fechadoEm)
        .addValue("kmFinal", req.kmFinal())
        .addValue("combFinal", req.nivelCombustivelFinal())
        .addValue("plantaoId", plantaoId));

    double kmPercorridos = Math.round((req.kmFinal() - kmInicial) * 10.0) / 10.0;

    Double totalLitrosObj = jdbc.queryForObject("""
        select coalesce(sum(litros), 0)
        from public.abastecimentos
        where plantao_id = :plantaoId
        """, new MapSqlParameterSource("plantaoId", plantaoId), Double.class);

    double totalLitros = totalLitrosObj != null ? totalLitrosObj : 0.0;
    Double consumoMedio = totalLitros > 0.0
        ? Math.round((kmPercorridos / totalLitros) * 100.0) / 100.0
        : null;

    List<RelatorioPlantaoResponse.VisitaResumo> visitas = jdbc.query("""
        select vo.id, o.nome, o.categoria, vo.entrada_em, vo.saida_em, vo.duracao_segundos
        from public.visitas_orgaos vo
        join public.orgaos_publicos o on o.id = vo.orgao_id
        where vo.plantao_id = :plantaoId
        order by vo.entrada_em asc
        """, new MapSqlParameterSource("plantaoId", plantaoId), this::mapVisita);

    OffsetDateTime abertoEm = ((java.sql.Timestamp) plantao.get("aberto_em"))
        .toInstant().atOffset(fechadoEm.getOffset());

    return new RelatorioPlantaoResponse(
        plantaoId,
        (String) plantao.get("prefixo"),
        (String) plantao.get("tipo"),
        (String) plantao.get("guarnicao"),
        abertoEm,
        fechadoEm,
        kmInicial,
        req.kmFinal(),
        kmPercorridos,
        ((Number) plantao.get("nivel_combustivel_inicial")).doubleValue(),
        req.nivelCombustivelFinal(),
        totalLitros,
        consumoMedio,
        visitas.size(),
        visitas
    );
  }

  private RelatorioPlantaoResponse.VisitaResumo mapVisita(ResultSet rs, int rowNum) throws SQLException {
    var entradaTs = rs.getTimestamp("entrada_em");
    var saidaTs = rs.getTimestamp("saida_em");
    var durObj = rs.getObject("duracao_segundos");

    return new RelatorioPlantaoResponse.VisitaResumo(
        rs.getObject("id", UUID.class),
        rs.getString("nome"),
        rs.getString("categoria"),
        entradaTs != null ? entradaTs.toInstant().atOffset(OffsetDateTime.now().getOffset()) : null,
        saidaTs != null ? saidaTs.toInstant().atOffset(OffsetDateTime.now().getOffset()) : null,
        durObj != null ? ((Number) durObj).intValue() : null
    );
  }
}
