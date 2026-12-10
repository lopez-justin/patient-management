package com.patientmanagement.authservice.service;

import com.patientmanagement.authservice.dto.UserCreateRequest;
import com.patientmanagement.authservice.dto.UserResponse;
import com.patientmanagement.authservice.entity.Role;
import com.patientmanagement.authservice.entity.UserEntity;
import com.patientmanagement.authservice.exception.DuplicateUsernameException;
import com.patientmanagement.authservice.mapper.UserMapper;
import com.patientmanagement.authservice.repository.UserRepository;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.Locale;

@Service
public class UserService {

    private final UserRepository userRepository;
    private final UserMapper userMapper;
    private final PasswordEncoder passwordEncoder;

    public UserService(UserRepository userRepository, UserMapper userMapper) {
        this.userRepository = userRepository;
        this.userMapper = userMapper;
        this.passwordEncoder = new BCryptPasswordEncoder();
    }

    @Transactional
    public UserResponse create(UserCreateRequest request) {
        String username = normalizeUsername(request.username());
        if (userRepository.existsByUsername(username)) {
            throw new DuplicateUsernameException(username);
        }
        UserEntity user = new UserEntity();
        user.setUsername(username);
        user.setPasswordHash(passwordEncoder.encode(request.password()));
        user.setRole(request.role());
        user.setEnabled(true);
        return userMapper.toResponse(userRepository.save(user));
    }

    @Transactional
    public void createIfMissing(String username, String rawPassword, Role role) {
        String normalized = normalizeUsername(username);
        if (userRepository.existsByUsername(normalized)) {
            return;
        }
        UserEntity user = new UserEntity();
        user.setUsername(normalized);
        user.setPasswordHash(passwordEncoder.encode(rawPassword));
        user.setRole(role);
        user.setEnabled(true);
        userRepository.save(user);
    }

    @Transactional(readOnly = true)
    public UserEntity findByUsername(String username) {
        return userRepository.findByUsername(normalizeUsername(username))
                .orElseThrow(() -> new IllegalArgumentException("User not found: " + username));
    }

    private String normalizeUsername(String username) {
        return username.trim().toLowerCase(Locale.ROOT);
    }
}
