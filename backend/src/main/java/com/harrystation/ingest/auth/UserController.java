package com.harrystation.ingest.auth;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import java.util.List;
import java.util.Map;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestAttribute;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/admin/users")
public class UserController {

    public record CreateUserRequest(
        @NotBlank(message = "用户名不能为空")
        @Size(max = 64, message = "用户名不能超过 64 个字符")
        String username,
        @NotBlank(message = "密码不能为空")
        @Size(max = 128, message = "密码不能超过 128 个字符")
        String password,
        String role,
        Boolean enabled
    ) {
    }

    public record UpdateUserRequest(String role, Boolean enabled) {
    }

    public record ResetPasswordRequest(
        @NotBlank(message = "新密码不能为空")
        @Size(max = 128, message = "新密码不能超过 128 个字符")
        String newPassword
    ) {
    }

    private final UserService userService;

    public UserController(UserService userService) {
        this.userService = userService;
    }

    @GetMapping
    public List<UserResponse> list() {
        return userService.list().stream().map(UserResponse::from).toList();
    }

    @GetMapping("/{id}")
    public UserResponse get(@PathVariable long id) {
        return UserResponse.from(userService.get(id));
    }

    @PostMapping
    public UserResponse create(@Valid @RequestBody CreateUserRequest request) {
        return UserResponse.from(
            userService.create(request.username(), request.password(), request.role(), request.enabled()));
    }

    @PutMapping("/{id}")
    public UserResponse update(
        @PathVariable long id,
        @RequestBody UpdateUserRequest request,
        @RequestAttribute(AdminAuthInterceptor.CURRENT_USER_ATTRIBUTE) AuthUser actor
    ) {
        return UserResponse.from(userService.update(id, request.role(), request.enabled(), actor.id()));
    }

    @PostMapping("/{id}/reset-password")
    public Map<String, Object> resetPassword(
        @PathVariable long id,
        @Valid @RequestBody ResetPasswordRequest request
    ) {
        userService.resetPassword(id, request.newPassword());
        return Map.of("message", "密码已重置");
    }
}
