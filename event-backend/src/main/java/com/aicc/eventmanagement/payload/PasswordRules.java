package com.aicc.eventmanagement.payload;

/**
 * One password rule for every account type, matching the password reset form:
 * 12 to 72 printable ASCII characters (72 is the BCrypt input limit).
 */
public final class PasswordRules {
    private PasswordRules() {}

    public static final String PATTERN = "[ -~]{12,72}";
    public static final String MESSAGE = "Use a password of 12 to 72 characters (letters, numbers, spaces or symbols).";
    public static final String USERNAME_PATTERN = "[a-zA-Z0-9._-]{3,50}";
    public static final String USERNAME_MESSAGE = "Use a username of 3 to 50 letters, numbers, dots, underscores or hyphens.";
}
