package com.eventledger.gateway.dto;

import com.eventledger.gateway.model.TransactionType;
import com.fasterxml.jackson.databind.JsonNode;
import jakarta.validation.constraints.*;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.math.BigDecimal;

@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class EventRequest {
    
    @NotBlank(message = "eventId is required")
    private String eventId;
    
    @NotBlank(message = "accountId is required")
    private String accountId;
    
    @NotNull(message = "type is required")
    private TransactionType type;
    
    @NotNull(message = "amount is required")
    @DecimalMin(value = "0.01", message = "amount must be greater than 0")
    private BigDecimal amount;
    
    @NotBlank(message = "currency is required")
    private String currency;
    
    @NotBlank(message = "eventTimestamp is required")
    @Pattern(regexp = "^\\d{4}-\\d{2}-\\d{2}T\\d{2}:\\d{2}:\\d{2}Z$", 
             message = "eventTimestamp must be in ISO 8601 format (e.g., 2026-05-15T14:02:11Z)")
    private String eventTimestamp;
    
    private JsonNode metadata;
}
