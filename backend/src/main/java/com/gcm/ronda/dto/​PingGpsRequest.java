package com.gcm.ronda.dto;

import java.time.OffsetDateTime;

public record PingGpsRequest(
    double latitude,
    double longitude,
    Double accuracyMetros,
    Double velocidadeKmh,
    OffsetDateTime registradoEm
) {}
