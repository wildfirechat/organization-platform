package cn.wildfirechat.org.shiro;

import cn.wildfirechat.org.jpa.User;
import cn.wildfirechat.org.jpa.UserRepository;
import org.apache.shiro.authc.LockedAccountException;
import org.apache.shiro.authc.UsernamePasswordToken;
import org.apache.shiro.authz.AuthorizationInfo;
import org.apache.shiro.authz.SimpleAuthorizationInfo;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * 管理员认证与授权映射测试（不启动 Spring 容器）。
 *
 * <p>验证：三角色 → 权限集、停用账号无权限且登录失败、未知账号返回 null、启用账号返回带盐凭据。
 */
class PasswordRealmTests {

    private PasswordRealm passwordRealm;
    private UserRepository userRepository;

    @BeforeEach
    void setUp() {
        passwordRealm = new PasswordRealm();
        userRepository = mock(UserRepository.class);
        ReflectionTestUtils.setField(passwordRealm, "userRepository", userRepository);
    }

    private User user(String account, String role, int status) {
        User user = new User();
        user.setAccount(account);
        user.setRole(role);
        user.setStatus(status);
        user.setSalt("test-salt");
        user.setPasswordMd5("test-md5");
        return user;
    }

    private SimpleAuthorizationInfo authorization(User user) {
        when(userRepository.findByAccount(user.getAccount())).thenReturn(Optional.of(user));
        AuthorizationInfo info = passwordRealm.doGetAuthorizationInfo(
                new org.apache.shiro.subject.SimplePrincipalCollection(user.getAccount(), "test"));
        return (SimpleAuthorizationInfo) info;
    }

    @Test
    void superAdminHasSuperPermission() {
        SimpleAuthorizationInfo info = authorization(user("root", User.ROLE_SUPER_ADMIN, 0));
        assertTrue(info.getRoles().contains(User.ROLE_SUPER_ADMIN));
        assertTrue(info.getStringPermissions().contains("user:view"));
        assertTrue(info.getStringPermissions().contains("user:admin"));
        assertTrue(info.getStringPermissions().contains("user:super"));
    }

    @Test
    void normalAdminHasAdminButNotSuperPermission() {
        SimpleAuthorizationInfo info = authorization(user("company_admin", User.ROLE_ADMIN, 0));
        assertTrue(info.getStringPermissions().contains("user:admin"));
        assertFalse(info.getStringPermissions().contains("user:super"));
    }

    @Test
    void viewerOnlyHasViewPermission() {
        SimpleAuthorizationInfo info = authorization(user("viewer", User.ROLE_VIEWER, 0));
        assertTrue(info.getStringPermissions().contains("user:view"));
        assertFalse(info.getStringPermissions().contains("user:admin"));
        assertFalse(info.getStringPermissions().contains("user:super"));
    }

    @Test
    void disabledAccountHasNoPermissions() {
        SimpleAuthorizationInfo info = authorization(user("disabled", User.ROLE_ADMIN, 1));
        assertTrue(info.getStringPermissions() == null || info.getStringPermissions().isEmpty());
    }

    @Test
    void unknownAccountHasNoPermissions() {
        when(userRepository.findByAccount("ghost")).thenReturn(Optional.empty());
        AuthorizationInfo info = passwordRealm.doGetAuthorizationInfo(
                new org.apache.shiro.subject.SimplePrincipalCollection("ghost", "test"));
        assertTrue(((SimpleAuthorizationInfo) info).getStringPermissions() == null
                || ((SimpleAuthorizationInfo) info).getStringPermissions().isEmpty());
    }

    @Test
    void disabledAccountCannotLogin() {
        when(userRepository.findByAccount("disabled"))
                .thenReturn(Optional.of(user("disabled", User.ROLE_ADMIN, 1)));
        assertThrows(LockedAccountException.class,
                () -> passwordRealm.doGetAuthenticationInfo(
                        new UsernamePasswordToken("disabled", "any")));
    }

    @Test
    void unknownAccountLoginReturnsNull() {
        when(userRepository.findByAccount("ghost")).thenReturn(Optional.empty());
        assertNull(passwordRealm.doGetAuthenticationInfo(new UsernamePasswordToken("ghost", "any")));
    }

    @Test
    void enabledAccountLoginReturnsSalt() {
        when(userRepository.findByAccount("company_admin"))
                .thenReturn(Optional.of(user("company_admin", User.ROLE_ADMIN, 0)));
        org.apache.shiro.authc.SimpleAuthenticationInfo info =
                (org.apache.shiro.authc.SimpleAuthenticationInfo) passwordRealm.doGetAuthenticationInfo(
                        new UsernamePasswordToken("company_admin", "any"));
        assertNotNull(info);
        assertEquals("test-md5", info.getCredentials());
        assertNotNull(info.getCredentialsSalt());
        assertEquals("company_admin", info.getPrincipals().getPrimaryPrincipal());
    }
}
