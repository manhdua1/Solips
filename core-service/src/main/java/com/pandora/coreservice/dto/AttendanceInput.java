package com.pandora.coreservice.dto;

import com.pandora.coreservice.entity.ShiftType;
import tools.jackson.core.JsonParser;
import tools.jackson.core.JsonToken;
import tools.jackson.databind.DeserializationContext;
import tools.jackson.databind.ValueDeserializer;

public final class AttendanceInput {
    private AttendanceInput() {
    }

    public static final class Minutes extends ValueDeserializer<Integer> {
        @Override
        public Integer deserialize(JsonParser parser, DeserializationContext context) {
            if (!parser.hasToken(JsonToken.VALUE_NUMBER_INT)) {
                return context.reportInputMismatch(Integer.class, "Expected an integer number of minutes");
            }
            return parser.getIntValue();
        }
    }

    public static final class Period extends ValueDeserializer<ShiftType> {
        @Override
        public ShiftType deserialize(JsonParser parser, DeserializationContext context) {
            if (parser.hasToken(JsonToken.VALUE_STRING)) {
                return switch (parser.getString()) {
                    case "MORNING" -> ShiftType.MORNING;
                    case "AFTERNOON" -> ShiftType.AFTERNOON;
                    default -> context.reportInputMismatch(ShiftType.class, "Expected MORNING or AFTERNOON");
                };
            }
            return context.reportInputMismatch(ShiftType.class, "Expected MORNING or AFTERNOON");
        }
    }
}