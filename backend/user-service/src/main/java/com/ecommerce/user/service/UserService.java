package com.ecommerce.user.service;

import com.ecommerce.user.dto.UserDTO;
import com.ecommerce.user.entity.User;
import com.ecommerce.user.exception.DuplicateResourceException;
import com.ecommerce.user.exception.InvalidRequestException;
import com.ecommerce.user.exception.ResourceNotFoundException;
import com.ecommerce.user.repository.UserRepository;
import com.ecommerce.user.security.JwtUtil;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.Locale;

/**
 * Core business service for user registration, credential authentication,
 * and profile management.
 */
@Service
public class UserService {

    private static final Logger logger = LoggerFactory.getLogger(UserService.class);

    private final UserRepository userRepository;
    private final PasswordEncoder passwordEncoder;
    private final JwtUtil jwtUtil;

    public UserService(UserRepository userRepository, PasswordEncoder passwordEncoder, JwtUtil jwtUtil) {
        this.userRepository = userRepository;
        this.passwordEncoder = passwordEncoder;
        this.jwtUtil = jwtUtil;
    }

    /**
     * Registers a new customer account, hashes the password with BCrypt, and returns a signed JWT.
     */
    @Transactional
    public UserDTO.AuthResponse register(UserDTO.RegisterRequest request) {
        String normalizedEmail = normalizeEmail(request.getEmail());
        if (userRepository.existsByEmail(normalizedEmail)) {
            throw new DuplicateResourceException("Email already registered", "DUPLICATE_EMAIL");
        }

        User user = new User();
        user.setFirstName(request.getFirstName().trim());
        user.setLastName(request.getLastName().trim());
        user.setEmail(normalizedEmail);
        user.setPhone(normalizeOptional(request.getPhone()));
        user.setPassword(passwordEncoder.encode(request.getPassword()));
        // Public registration must not allow clients to assign themselves administrator privileges.
        user.setRole(User.Role.CUSTOMER);
        user.setStatus(User.UserStatus.ACTIVE);

        user = userRepository.save(user);
        logger.info("User registered successfully with id={}", user.getId());

        return buildAuthResponse(user);
    }

    /**
     * Authenticates a user by email and password and issues a new JWT access token.
     */
    @Transactional(readOnly = true)
    public UserDTO.AuthResponse login(UserDTO.LoginRequest request) {
        String normalizedEmail = normalizeEmail(request.getEmail());
        User user = userRepository.findByEmail(normalizedEmail)
                .orElseThrow(() -> {
                    logger.warn("Login failed: account not found");
                    return new InvalidRequestException("Invalid email or password", "INVALID_CREDENTIALS");
                });

        if (!passwordEncoder.matches(request.getPassword(), user.getPassword())) {
            logger.warn("Login failed: invalid password for userId={}", user.getId());
            throw new InvalidRequestException("Invalid email or password", "INVALID_CREDENTIALS");
        }

        if (user.getStatus() != User.UserStatus.ACTIVE) {
            throw new InvalidRequestException("Account is not active", "ACCOUNT_INACTIVE");
        }

        logger.info("User logged in successfully with id={}", user.getId());
        return buildAuthResponse(user);
    }

    @Transactional(readOnly = true)
    public UserDTO getUserById(Long id) {
        User user = userRepository.findById(id)
                .orElseThrow(() -> new ResourceNotFoundException("User not found with id: " + id));
        return mapToDTO(user);
    }

    @Transactional(readOnly = true)
    public UserDTO getUserByEmail(String email) {
        String normalizedEmail = normalizeEmail(email);
        User user = userRepository.findByEmail(normalizedEmail)
                .orElseThrow(() -> new ResourceNotFoundException("User not found with email: " + normalizedEmail));
        return mapToDTO(user);
    }

    /**
     * Applies partial profile updates to an existing user without modifying role, status, or password.
     */
    @Transactional
    public UserDTO updateUser(Long id, UserDTO.UpdateRequest request) {
        User user = userRepository.findById(id)
                .orElseThrow(() -> new ResourceNotFoundException("User not found with id: " + id));

        if (request.getFirstName() != null) {
            String trimmed = request.getFirstName().trim();
            if (trimmed.length() < 2) {
                throw new InvalidRequestException("First name must be at least 2 characters");
            }
            user.setFirstName(trimmed);
        }
        if (request.getLastName() != null) {
            String trimmed = request.getLastName().trim();
            if (trimmed.length() < 2) {
                throw new InvalidRequestException("Last name must be at least 2 characters");
            }
            user.setLastName(trimmed);
        }
        if (request.getPhone() != null) {
            String trimmed = request.getPhone().trim();
            if (trimmed.length() < 10) {
                throw new InvalidRequestException("Phone must be at least 10 characters");
            }
            user.setPhone(trimmed);
        }

        user = userRepository.save(user);
        logger.info("User updated successfully with id={}", user.getId());
        return mapToDTO(user);
    }

    private UserDTO.AuthResponse buildAuthResponse(User user) {
        String token = jwtUtil.generateToken(user.getId(), user.getEmail(), user.getRole().name());
        return new UserDTO.AuthResponse(
                token,
                user.getId(),
                user.getEmail(),
                user.getFirstName(),
                user.getLastName(),
                user.getRole().name());
    }

    private String normalizeEmail(String email) {
        return email == null ? "" : email.trim().toLowerCase(Locale.ROOT);
    }

    private String normalizeOptional(String value) {
        if (value == null) {
            return null;
        }
        String trimmed = value.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }

    private UserDTO mapToDTO(User user) {
        UserDTO dto = new UserDTO();
        dto.setId(user.getId());
        dto.setFirstName(user.getFirstName());
        dto.setLastName(user.getLastName());
        dto.setEmail(user.getEmail());
        dto.setPhone(user.getPhone());
        dto.setRole(user.getRole().name());
        dto.setStatus(user.getStatus().name());
        dto.setCreatedAt(user.getCreatedAt());
        return dto;
    }
}
