package com.patientmanagement.authservice.service;

import com.patientmanagement.authservice.entity.RefreshTokenEntity;
import com.patientmanagement.authservice.entity.UserEntity;
import com.patientmanagement.authservice.repository.RefreshTokenRepository;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.HexFormat;
import java.util.UUID;

@Service
public class RefreshTokenService {

    private final RefreshTokenRepository refreshTokenRepository;
    private final Duration refreshTokenTtl;
    private final SecureRandom secureRandom = new SecureRandom();

    public RefreshTokenService(
            RefreshTokenRepository refreshTokenRepository,
            @Value("${app.jwt.refresh-token-ttl}") Duration refreshTokenTtl) {
        this.refreshTokenRepository = refreshTokenRepository;
        this.refreshTokenTtl = refreshTokenTtl;
    }

    @Transactional
    public IssuedRefreshToken issue(UserEntity user) {
        return issue(user, UUID.randomUUID().toString());
    }

    @Transactional(noRollbackFor = InvalidRefreshTokenException.class)
    public IssuedRefreshToken rotate(String rawToken) {
        RefreshTokenEntity current = refreshTokenRepository.findByTokenHash(hash(rawToken))
                .orElseThrow(InvalidRefreshTokenException::new);

        if (current.isRevoked() || current.getReplacedByTokenId() != null) {
            refreshTokenRepository.revokeActiveByFamilyId(current.getFamilyId());
            throw new InvalidRefreshTokenException();
        }
        if (current.getExpiresAt().isBefore(Instant.now())) {
            current.setRevoked(true);
            refreshTokenRepository.save(current);
            throw new InvalidRefreshTokenException();
        }

        IssuedRefreshToken next = issue(current.getUser(), current.getFamilyId());
        current.setRevoked(true);
        current.setReplacedByTokenId(next.entity().getId());
        refreshTokenRepository.save(current);
        return next;
    }

    @Transactional
    public void revoke(String rawToken) {
        RefreshTokenEntity token = refreshTokenRepository.findByTokenHash(hash(rawToken))
                .orElseThrow(InvalidRefreshTokenException::new);
        if (!token.isRevoked()) {
            token.setRevoked(true);
            refreshTokenRepository.save(token);
        }
    }

    private IssuedRefreshToken issue(UserEntity user, String familyId) {
        String raw = generateRawToken();
        RefreshTokenEntity entity = new RefreshTokenEntity();
        entity.setTokenHash(hash(raw));
        entity.setUser(user);
        entity.setFamilyId(familyId);
        entity.setExpiresAt(Instant.now().plus(refreshTokenTtl));
        entity.setRevoked(false);
        return new IssuedRefreshToken(raw, refreshTokenRepository.save(entity));
    }

    private String generateRawToken() {
        byte[] bytes = new byte[64];
        secureRandom.nextBytes(bytes);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    static String hash(String rawToken) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            return HexFormat.of().formatHex(digest.digest(rawToken.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 not available", e);
        }
    }

    public record IssuedRefreshToken(String rawToken, RefreshTokenEntity entity) {
    }
}
