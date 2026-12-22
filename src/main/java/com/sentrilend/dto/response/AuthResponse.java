package com.sentrilend.dto.response;

import com.sentrilend.enums.Role;
import lombok.Builder;
import lombok.Data;

@Data
@Builder
public class AuthResponse {
    private Long userId;
    private String token;
    private String username;
    private String email;
    private Role role;
}
