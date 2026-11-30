package com.shopstream.coreapi.auth;

import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

import org.springframework.http.HttpStatus;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.shopstream.coreapi.common.ApiException;
import com.shopstream.coreapi.notification.EmailService;
import com.shopstream.coreapi.user.Role;
import com.shopstream.coreapi.user.User;
import com.shopstream.coreapi.user.UserRepository;
import com.shopstream.coreapi.user.UserStatus;

@Service
public class AuthService {
    private static final String DUMMY_PASSWORD_HASH =
            "$2a$10$N9qo8uLOickgx2ZMRZoMyeIjZAgcfl7p92ldGxad68LJZdL17lhWy";

    private final UserRepository users;
    private final PasswordEncoder passwordEncoder;
    private final TokenService tokenService;
    private final RefreshTokenRepository refreshTokens;
    private final PasswordResetTokenRepository resetTokens;
    private final EmailVerificationTokenRepository verificationTokens;
    private final EmailService emailService;
    private final String publicUrl;

    public AuthService(UserRepository users, PasswordEncoder passwordEncoder,
            TokenService tokenService, RefreshTokenRepository refreshTokens,
            PasswordResetTokenRepository resetTokens, EmailVerificationTokenRepository verificationTokens,
            EmailService emailService,
            @Value("${app.public-url}") String publicUrl) {
        this.users = users;
        this.passwordEncoder = passwordEncoder;
        this.tokenService = tokenService;
        this.refreshTokens = refreshTokens;
        this.resetTokens = resetTokens;
        this.verificationTokens = verificationTokens;
        this.emailService = emailService;
        this.publicUrl = publicUrl.replaceAll("/+$", "");
    }

    @Transactional
    public User register(RegisterRequest request) {
        String email = request.email().trim().toLowerCase();
        Role role = request.role() == null ? Role.CUSTOMER : request.role();

        if (role == Role.ADMIN) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "Cannot register as ADMIN");
        }
        if (users.existsByEmailIgnoreCase(email)) {
            throw new ApiException(HttpStatus.CONFLICT, "Email already registered");
        }

        User user = new User(
                email,
                passwordEncoder.encode(request.password()),
                request.fullName().trim(),
                role);
        User saved = users.save(user);
        sendVerification(saved);
        return saved;
    }

    @Transactional
    public AuthResponse login(LoginRequest request) {
        User user = users.findByEmailIgnoreCase(request.email().trim()).orElse(null);

        // Always perform BCrypt work, including for unknown emails, to avoid
        // making account enumeration observable through response timing.
        String passwordHash = user == null ? DUMMY_PASSWORD_HASH : user.getPasswordHash();
        if (!passwordEncoder.matches(request.password(), passwordHash) || user == null) {
            throw invalidCredentials();
        }
        if (user.getStatus() != UserStatus.ACTIVE) {
            throw new ApiException(HttpStatus.FORBIDDEN, "Account is suspended");
        }

        return issueTokenPair(user);
    }

    /**
     * Exchange a valid refresh token for a new access + refresh token pair.
     * The old refresh token is revoked (rotation).
     */
    @Transactional
    public AuthResponse refresh(String rawRefreshToken) {
        String hash = TokenService.hash(rawRefreshToken);
        RefreshToken stored = refreshTokens.findByTokenHash(hash)
                .orElseThrow(() -> new ApiException(HttpStatus.UNAUTHORIZED, "Invalid refresh token"));

        if (stored.isRevoked() || stored.isExpired()) {
            // A revoked token presented again is a replay signal. Invalidate
            // the whole token family rather than allowing session reuse.
            if (stored.isRevoked()) {
                refreshTokens.revokeAllForUser(stored.getUserId());
            }
            throw new ApiException(HttpStatus.UNAUTHORIZED, "Refresh token expired or revoked");
        }

        UUID userId = Objects.requireNonNull(stored.getUserId());
        User user = users.findById(userId)
                .orElseThrow(() -> new ApiException(HttpStatus.UNAUTHORIZED, "User not found"));

        if (user.getStatus() != UserStatus.ACTIVE) {
            throw new ApiException(HttpStatus.FORBIDDEN, "Account is suspended");
        }

        // Rotate: revoke the old token and issue a new pair.
        stored.revoke();
        return issueTokenPair(user);
    }

    /** Revoke the supplied refresh token. The access token stays valid until it expires (max 60 min). */
    @Transactional
    public void logout(String rawRefreshToken) {
        String hash = TokenService.hash(rawRefreshToken);
        refreshTokens.findByTokenHash(hash).ifPresent(token -> token.revoke());
    }

    /** Revoke all refresh tokens for a user. Called by admin suspend or password change. */
    @Transactional
    public void logoutAll(UUID userId) {
        refreshTokens.revokeAllForUser(userId);
    }

    /**
     * Send a password reset email. Always returns 200 (no user enumeration).
     * Rate limiting is at the HTTP level (LoginRateLimitFilter covers /auth/**).
     */
    @Transactional
    public void requestPasswordReset(String email) {
        users.findByEmailIgnoreCase(email.trim().toLowerCase()).ifPresent(user -> {
            // Invalidate any old unused tokens first.
            resetTokens.expireAllForUser(user.getId());

            String raw = tokenService.generateRefreshToken(); // same RNG, different purpose
            String hash = TokenService.hash(raw);
            Instant expiresAt = Instant.now().plusSeconds(3600); // 1 hour
            resetTokens.save(new PasswordResetToken(user.getId(), hash, expiresAt));

            emailService.send(
                    user.getEmail(),
                    "Reset your ShopStream password",
                    "Reset your password using this link (valid for 1 hour):\n\n"
                            + publicUrl + "/auth/reset-password?token=" + raw
                            + "\n\nIf you did not request this, ignore this email.");
        });
    }

    @Transactional
    public void confirmPasswordReset(String rawToken, String newPassword) {
        String hash = TokenService.hash(rawToken);
        PasswordResetToken token = resetTokens.findByTokenHash(hash)
                .orElseThrow(() -> new ApiException(HttpStatus.BAD_REQUEST, "Invalid or expired reset token"));

        if (token.isUsed() || token.isExpired()) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "Invalid or expired reset token");
        }

        User user = users.findById(Objects.requireNonNull(token.getUserId()))
                .orElseThrow(() -> new ApiException(HttpStatus.BAD_REQUEST, "Invalid or expired reset token"));

        user.setPasswordHash(passwordEncoder.encode(newPassword));
        token.markUsed();

        // Revoke all refresh tokens so existing sessions end.
        refreshTokens.revokeAllForUser(user.getId());
    }

    @Transactional
    public void changePassword(UUID userId, String currentPassword, String newPassword) {
        User user = users.findById(userId)
                .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "User not found"));
        if (!passwordEncoder.matches(currentPassword, user.getPasswordHash())) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "Current password is incorrect");
        }
        user.setPasswordHash(passwordEncoder.encode(newPassword));
        refreshTokens.revokeAllForUser(userId);
    }

    @Transactional
    public void verifyEmail(String rawToken) {
        EmailVerificationToken token = verificationTokens.findByTokenHash(TokenService.hash(rawToken))
                .orElseThrow(() -> new ApiException(HttpStatus.BAD_REQUEST, "Invalid or expired verification token"));
        if (token.isUsed() || token.isExpired()) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "Invalid or expired verification token");
        }
        User user = users.findById(Objects.requireNonNull(token.getUserId()))
                .orElseThrow(() -> new ApiException(HttpStatus.BAD_REQUEST, "Invalid verification token"));
        user.markEmailVerified();
        token.markUsed();
    }

    private void sendVerification(User user) {
        verificationTokens.expireAllForUser(user.getId());
        String raw = tokenService.generateRefreshToken();
        verificationTokens.save(new EmailVerificationToken(user.getId(), TokenService.hash(raw),
                Instant.now().plusSeconds(86400)));
        emailService.send(user.getEmail(), "Verify your ShopStream email",
                "Verify your email: " + publicUrl + "/auth/verify-email?token=" + raw);
    }

    // ---------- helpers ----------

    private AuthResponse issueTokenPair(User user) {
        TokenService.IssuedToken access = tokenService.issue(user);

        String rawRefresh = tokenService.generateRefreshToken();
        String hash = TokenService.hash(rawRefresh);
        Instant expiresAt = Instant.now().plusSeconds(tokenService.refreshTtlSeconds());
        refreshTokens.save(new RefreshToken(user.getId(), hash, expiresAt));

        return new AuthResponse(access.value(), "Bearer", access.expiresInSeconds(),
                rawRefresh, UserResponse.from(user));
    }

    private static ApiException invalidCredentials() {
        return new ApiException(HttpStatus.UNAUTHORIZED, "Invalid email or password");
    }
}
