package com.rowad.shared.api;

import jakarta.validation.constraints.NotNull;
import java.util.List;
import java.util.UUID;

public record TaskLineOptionRequestDto(@NotNull UUID orderLineId,
        @NotNull List<String> optionCodes) {}
