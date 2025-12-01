package com.fusecode.takehometask.dto;

import com.fasterxml.jackson.annotation.JsonProperty;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.time.OffsetDateTime;
import java.util.UUID;

@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class CursorData {
    @JsonProperty("ts")
    private OffsetDateTime timestamp;
    
    @JsonProperty("id")
    private UUID id;
}
