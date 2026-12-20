package com.aicc.eventmanagement.payload;

/**
 * Authentication response containing the bearer access token, role, and optional user profile.
 */
public class JwtResponse {
    private String accessToken;
    private String role;
    private String type = "Bearer";
    private UserResponse user;

    public JwtResponse(String accessToken, String role) {
        this.accessToken = accessToken;
        this.role = role;
    }

    public JwtResponse(String accessToken, UserResponse user) {
        this(accessToken, user.getRole());
        this.user = user;
    }

    @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL)
    public UserResponse getUser() {
        return user;
    }

    public String getAccessToken() {
        return accessToken;
    }

    public void setAccessToken(String accessToken) {
        this.accessToken = accessToken;
    }

    public String getRole() {
        return role;
    }

    public void setRole(String role) {
        this.role = role;
    }

    public String getTokenType() {
        return type;
    }

    public void setTokenType(String tokenType) {
        this.type = tokenType;
    }
}
