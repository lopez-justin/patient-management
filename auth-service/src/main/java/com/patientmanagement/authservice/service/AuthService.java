package com.patientmanagement.authservice.service;

import com.patientmanagement.authservice.dto.LoginRequest;
import com.patientmanagement.authservice.dto.MeResponse;
import com.patientmanagement.authservice.dto.TokenResponse;
import com.patientmanagement.authservice.entity.RefreshTokenEntity;
import com.patientmanagement.authservice.entity.UserEntity;
import com.patientmanagement.authservice.repository.UserRepository;
import com.patientmanagement.authservice.security.JwtService;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.Locale;

@Service
public class AuthService {

    private final UserRepository userRepository;
    private final RefreshTokenService refreshTokenService;
    private final JwtService jwtService;
    private final PasswordEncoder passwordEncoder;

    public AuthService(UserRepository userRepository, RefreshTokenService refreshTokenService, JwtService jwtService) {
        this.userRepository = userRepository;
        this.refreshTokenService = refreshTokenService;
        this.jwtService = jwtService;
        this.passwordEncoder = new BCryptPasswordEncoder();
    }

    @Transactional
    public TokenResponse login(LoginRequest request) {
        String username = normalizeUsername(request.username());
        UserEntity user = userRepository.findByUsername(username)
                .orElseThrow(InvalidCredentialsException::new);
        if (!user.isEnabled() || !passwordEncoder.matches(request.password(), user.getPasswordHash())) {
            throw new InvalidCredentialsException();
        }
        return issueTokens(user);
    }

    @Transactional(noRollbackFor = InvalidRefreshTokenException.class)
    public TokenResponse refresh(String rawRefreshToken) {
        RefreshTokenService.IssuedRefreshToken issued = refreshTokenService.rotate(rawRefreshToken);
        RefreshTokenEntity token = issued.entity();
        UserEntity user = token.getUser();
        if (!user.isEnabled()) {
            refreshTokenService.revoke(issued.rawToken());
            throw new InvalidCredentialsException();
        }
        JwtService.IssuedAccessToken access = jwtService.issueAccessToken(user);
        return TokenResponse.bearer(access.value(), access.expiresInSeconds(), issued.rawToken());
    }

    @Transactional(noRollbackFor = InvalidRefreshTokenException.class)
    public void logout(String rawRefreshToken) {
        refreshTokenService.revoke(rawRefreshToken);
    }

    @Transactional(readOnly = true)
    public MeResponse me(String bearerToken) {
        Jwt jwt = jwtService.decode(bearerToken);
        String userId = jwt.getSubject();
        UserEntity user = userRepository.findById(userId)
                .orElseThrow(InvalidCredentialsException::new);
        return new MeResponse(user.getId(), user.getUsername(), user.getRole().name());
    }

    private TokenResponse issueTokens(UserEntity user) {
        JwtService.IssuedAccessToken access = jwtService.issueAccessToken(user);
        RefreshTokenService.IssuedRefreshToken refresh = refreshTokenService.issue(user);
        return TokenResponse.bearer(access.value(), access.expiresInSeconds(), refresh.rawToken());
    }

    private String normalizeUsername(String username) {
        return username.trim().toLowerCase(Locale.ROOT);
    }
}
