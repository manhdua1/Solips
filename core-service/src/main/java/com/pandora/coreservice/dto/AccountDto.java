package com.pandora.coreservice.dto;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonSetter;
import com.fasterxml.jackson.annotation.Nulls;
import com.pandora.coreservice.entity.Role;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import lombok.Getter;
import tools.jackson.core.JsonParser;
import tools.jackson.core.JsonToken;
import tools.jackson.databind.DeserializationContext;
import tools.jackson.databind.ValueDeserializer;
import tools.jackson.databind.annotation.JsonDeserialize;

import java.util.UUID;

public final class AccountDto {
    private AccountDto() {}

    public record Account(UUID id, String username, Role role, boolean enabled,
                          @JsonInclude(JsonInclude.Include.ALWAYS) UUID employeeId, boolean isSelf) {}

    @Getter
    public static final class Create {
        @NotBlank
        @JsonDeserialize(using = TextInput.class)
        private String username;

        @NotBlank
        @JsonDeserialize(using = TextInput.class)
        private String password;

        @NotNull
        @JsonDeserialize(using = RoleInput.class)
        private Role role;

        @JsonDeserialize(using = EmployeeIdInput.class)
        private UUID employeeId;
    }

    @Getter
    public static final class Patch {
        @JsonSetter(nulls = Nulls.FAIL)
        @JsonDeserialize(using = RoleInput.class)
        private Role role;

        @JsonSetter(nulls = Nulls.FAIL)
        @JsonDeserialize(using = BooleanInput.class)
        private Boolean enabled;
    }

    @Getter
    public static final class ResetPassword {
        @NotBlank
        @JsonDeserialize(using = TextInput.class)
        private String newPassword;
    }

    public static final class TextInput extends ValueDeserializer<String> {
        @Override
        public String deserialize(JsonParser parser, DeserializationContext context) {
            return parser.hasToken(JsonToken.VALUE_STRING) ? parser.getString()
                    : context.reportInputMismatch(String.class, "Expected a string");
        }
    }

    public static final class RoleInput extends ValueDeserializer<Role> {
        @Override
        public Role deserialize(JsonParser parser, DeserializationContext context) {
            if (parser.hasToken(JsonToken.VALUE_STRING)) {
                return switch (parser.getString()) {
                    case "Admin" -> Role.Admin;
                    case "Manager" -> Role.Manager;
                    case "Employee" -> Role.Employee;
                    default -> context.reportInputMismatch(Role.class, "Expected Admin, Manager or Employee");
                };
            }
            return context.reportInputMismatch(Role.class, "Expected a role string");
        }
    }

    public static final class EmployeeIdInput extends ValueDeserializer<UUID> {
        @Override
        public UUID deserialize(JsonParser parser, DeserializationContext context) {
            if (parser.hasToken(JsonToken.VALUE_STRING)) {
                String text = parser.getString();
                try {
                    UUID id = UUID.fromString(text);
                    if (id.toString().equalsIgnoreCase(text)) {
                        return id;
                    }
                } catch (IllegalArgumentException ignored) {
                    // Use the same input error for all malformed IDs.
                }
            }
            return context.reportInputMismatch(UUID.class, "Expected an employee UUID");
        }
    }

    public static final class BooleanInput extends ValueDeserializer<Boolean> {
        @Override
        public Boolean deserialize(JsonParser parser, DeserializationContext context) {
            return switch (parser.currentToken()) {
                case VALUE_TRUE -> true;
                case VALUE_FALSE -> false;
                default -> context.reportInputMismatch(Boolean.class, "Expected a boolean");
            };
        }
    }
}
