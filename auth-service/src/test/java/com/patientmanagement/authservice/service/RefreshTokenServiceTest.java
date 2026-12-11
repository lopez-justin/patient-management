package com.patientmanagement.authservice.service;

import com.patientmanagement.authservice.entity.RefreshTokenEntity;
import com.patientmanagement.authservice.entity.Role;
import com.patientmanagement.authservice.entity.UserEntity;
import com.patientmanagement.authservice.repository.RefreshTokenRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.Duration;
import java.time.Instant;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class RefreshTokenServiceTest {

    @Mock
    private RefreshTokenRepository refreshTokenRepository;

    private RefreshTokenService refreshTokenService;

    @BeforeEach
    void setUp() {
        refreshTokenService = new RefreshTokenService(refreshTokenRepository, Duration.ofDays(30));
    }

    @Test
    void issueStoresHashedToken() {
        UserEntity user = user();
        when(refreshTokenRepository.save(any(RefreshTokenEntity.class))).thenAnswer(inv -> inv.getArgument(0));

        RefreshTokenService.IssuedRefreshToken issued = refreshTokenService.issue(user);

        ArgumentCaptor<RefreshTokenEntity> captor = ArgumentCaptor.forClass(RefreshTokenEntity.class);
        verify(refreshTokenRepository).save(captor.capture());
        RefreshTokenEntity stored = captor.getValue();
        assertThat(stored.getTokenHash()).isEqualTo(RefreshTokenService.hash(issued.rawToken()));
        assertThat(stored.getTokenHash()).isNotEqualTo(issued.rawToken());
        assertThat(stored.getUser()).isSameAs(user);
        assertThat(stored.getFamilyId()).isNotBlank();
        assertThat(stored.isRevoked()).isFalse();
        assertThat(stored.getExpiresAt()).isAfter(Instant.now());
    }

    @Test
    void rotateIssuesNewTokenAndRevokesPrevious() {
        UserEntity user = user();
        RefreshTokenEntity current = token(user, "family-1", false, null, Instant.now().plus(Duration.ofDays(1)));
        current.setId("token-1");
        String raw = "raw-token";
        when(refreshTokenRepository.findByTokenHash(RefreshTokenService.hash(raw))).thenReturn(Optional.of(current));
        when(refreshTokenRepository.save(any(RefreshTokenEntity.class))).thenAnswer(inv -> {
            RefreshTokenEntity e = inv.getArgument(0);
            if (e.getId() == null) {
                e.setId("token-2");
            }
            return e;
        });

        RefreshTokenService.IssuedRefreshToken next = refreshTokenService.rotate(raw);

        assertThat(current.isRevoked()).isTrue();
        assertThat(current.getReplacedByTokenId()).isEqualTo("token-2");
        assertThat(next.entity().getFamilyId()).isEqualTo("family-1");
        assertThat(next.entity().getUser()).isSameAs(user);
        assertThat(next.entity().isRevoked()).isFalse();
        assertThat(next.entity().getTokenHash()).isEqualTo(RefreshTokenService.hash(next.rawToken()));
    }

    @Test
    void reuseOfRotatedTokenRevokesFamily() {
        UserEntity user = user();
        RefreshTokenEntity rotated = token(user, "family-1", true, "token-2", Instant.now().plus(Duration.ofDays(1)));
        rotated.setId("token-1");
        String raw = "raw-token";
        when(refreshTokenRepository.findByTokenHash(RefreshTokenService.hash(raw))).thenReturn(Optional.of(rotated));

        assertThatThrownBy(() -> refreshTokenService.rotate(raw))
                .isInstanceOf(InvalidRefreshTokenException.class);

        verify(refreshTokenRepository).revokeActiveByFamilyId("family-1");
        verify(refreshTokenRepository, never()).save(any());
    }

    @Test
    void revokeMakesTokenInvalid() {
        UserEntity user = user();
        RefreshTokenEntity current = token(user, "family-1", false, null, Instant.now().plus(Duration.ofDays(1)));
        current.setId("token-1");
        String raw = "raw-token";
        when(refreshTokenRepository.findByTokenHash(RefreshTokenService.hash(raw))).thenReturn(Optional.of(current));
        when(refreshTokenRepository.save(any(RefreshTokenEntity.class))).thenAnswer(inv -> inv.getArgument(0));

        refreshTokenService.revoke(raw);

        assertThat(current.isRevoked()).isTrue();
        verify(refreshTokenRepository).save(current);
    }

    private static UserEntity user() {
        UserEntity user = new UserEntity();
        user.setId("user-1");
        user.setUsername("staff1");
        user.setPasswordHash("hash");
        user.setRole(Role.STAFF);
        user.setEnabled(true);
        return user;
    }

    private static RefreshTokenEntity token(UserEntity user, String familyId, boolean revoked, String replacedBy, Instant expiresAt) {
        RefreshTokenEntity token = new RefreshTokenEntity();
        token.setUser(user);
        token.setFamilyId(familyId);
        token.setRevoked(revoked);
        token.setReplacedByTokenId(replacedBy);
        token.setExpiresAt(expiresAt);
        token.setTokenHash("hash");
        return token;
    }
}
