package cn.wildfirechat.org.scope;

import cn.wildfirechat.org.jpa.*;
import cn.wildfirechat.org.tree.OrganizationTreeCache;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.*;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * 管理范围解析测试（不启动 Spring 容器，用 mock 组织树与仓储）。
 *
 * <p>覆盖：超管/只读管理员/停用账号、公司范围含全部下级、部门范围含祖先导航、多范围并集、
 * 客户端可见性的 all / own_company / 外部人员。
 */
class ScopeServiceScopeTests {

    private ScopeService scopeService;
    private AdminScopeRepository adminScopeRepository;
    private EmploymentRepository employmentRepository;
    private SystemConfigRepository systemConfigRepository;
    private OrganizationTreeCache cache;

    private static final int COMPANY_A = 1;
    private static final int CENTER = 10;
    private static final int DEV = 100;
    private static final int MARKET = 11;
    private static final int COMPANY_B = 2;

    @BeforeEach
    void setUp() {
        scopeService = new ScopeService();
        adminScopeRepository = mock(AdminScopeRepository.class);
        employmentRepository = mock(EmploymentRepository.class);
        systemConfigRepository = mock(SystemConfigRepository.class);
        cache = mock(OrganizationTreeCache.class);

        ReflectionTestUtils.setField(scopeService, "userRepository", mock(UserRepository.class));
        ReflectionTestUtils.setField(scopeService, "adminScopeRepository", adminScopeRepository);
        ReflectionTestUtils.setField(scopeService, "employmentRepository", employmentRepository);
        ReflectionTestUtils.setField(scopeService, "employmentDeptRepository", mock(EmploymentDeptRepository.class));
        ReflectionTestUtils.setField(scopeService, "systemConfigRepository", systemConfigRepository);
        ReflectionTestUtils.setField(scopeService, "organizationTreeCache", cache);

        // 组织树：1(公司A) -> 10(技术中心) -> 100(研发部)；1 -> 11(市场部)；2(公司B)
        when(cache.exists(COMPANY_A)).thenReturn(true);
        when(cache.exists(CENTER)).thenReturn(true);
        when(cache.exists(DEV)).thenReturn(true);
        when(cache.exists(MARKET)).thenReturn(true);
        when(cache.exists(COMPANY_B)).thenReturn(true);
        when(cache.isCompany(COMPANY_A)).thenReturn(true);
        when(cache.isCompany(COMPANY_B)).thenReturn(true);
        when(cache.isCompany(CENTER)).thenReturn(false);
        when(cache.isCompany(DEV)).thenReturn(false);
        when(cache.ancestors(CENTER)).thenReturn(Collections.singletonList(COMPANY_A));
        when(cache.ancestors(DEV)).thenReturn(Arrays.asList(COMPANY_A, CENTER));
        when(cache.ancestors(MARKET)).thenReturn(Collections.singletonList(COMPANY_A));
        when(cache.subtree(COMPANY_A)).thenReturn(new HashSet<>(Arrays.asList(COMPANY_A, CENTER, DEV, MARKET)));
        when(cache.subtree(CENTER)).thenReturn(new HashSet<>(Arrays.asList(CENTER, DEV)));
        when(cache.subtree(DEV)).thenReturn(new HashSet<>(Collections.singletonList(DEV)));
        when(cache.subtree(MARKET)).thenReturn(new HashSet<>(Collections.singletonList(MARKET)));
        when(cache.subtree(COMPANY_B)).thenReturn(new HashSet<>(Collections.singletonList(COMPANY_B)));
        when(cache.companyOf(COMPANY_A)).thenReturn(COMPANY_A);
        when(cache.companyOf(CENTER)).thenReturn(COMPANY_A);
        when(cache.companyOf(DEV)).thenReturn(COMPANY_A);
        when(cache.companyOf(MARKET)).thenReturn(COMPANY_A);
        when(cache.companyOf(COMPANY_B)).thenReturn(COMPANY_B);
    }

    private User user(String account, String role, int status) {
        User user = new User();
        user.setAccount(account);
        user.setRole(role);
        user.setStatus(status);
        return user;
    }

    private AdminScopeEntity scope(String account, String type, int orgId) {
        AdminScopeEntity entity = new AdminScopeEntity();
        entity.adminAccount = account;
        entity.scopeType = type;
        entity.organizationId = orgId;
        entity.includeChildren = true;
        return entity;
    }

    @Test
    void superAdminGetsPlatformScope() {
        ScopeContext scope = scopeService.adminScope(user("root", User.ROLE_SUPER_ADMIN, 0));
        assertTrue(scope.isPlatformAdmin());
        assertFalse(scope.isReadOnly());
        assertTrue(scope.canManageOrg(COMPANY_B));
    }

    @Test
    void viewerGetsReadOnlyPlatformScope() {
        ScopeContext scope = scopeService.adminScope(user("readonly", User.ROLE_VIEWER, 0));
        assertTrue(scope.isPlatformAdmin());
        assertTrue(scope.isReadOnly());
        assertFalse(scope.canManageOrg(COMPANY_A));
    }

    @Test
    void disabledAdminGetsEmptyScope() {
        ScopeContext scope = scopeService.adminScope(user("disabled", User.ROLE_ADMIN, 1));
        assertFalse(scope.isPlatformAdmin());
        assertFalse(scope.canViewOrg(COMPANY_A));
        assertFalse(scope.canManageOrg(COMPANY_A));
    }

    @Test
    void adminWithoutScopeSeesNothing() {
        when(adminScopeRepository.findByAdminAccount("nobody")).thenReturn(Collections.emptyList());
        ScopeContext scope = scopeService.adminScope(user("nobody", User.ROLE_ADMIN, 0));
        assertFalse(scope.canViewOrg(COMPANY_A));
        assertFalse(scope.canManageOrg(COMPANY_A));
    }

    @Test
    void companyScopeCoversWholeSubtreeAndFutureDepartments() {
        when(adminScopeRepository.findByAdminAccount("a-admin"))
                .thenReturn(Collections.singletonList(scope("a-admin", AdminScopeEntity.TYPE_COMPANY, COMPANY_A)));
        ScopeContext scope = scopeService.adminScope(user("a-admin", User.ROLE_ADMIN, 0));
        assertTrue(scope.canManageOrg(COMPANY_A));
        assertTrue(scope.canManageOrg(CENTER));
        assertTrue(scope.canManageOrg(DEV));
        assertTrue(scope.canManageOrg(MARKET));
        assertTrue(scope.canManageCompany(COMPANY_A));
        assertFalse(scope.canViewOrg(COMPANY_B));
        // 未来新增部门（同公司 subtree 内）也会纳入：由组织树快照动态展开，不依赖固定 ID 集合
    }

    @Test
    void departmentScopeMakesAncestorsNavOnly() {
        when(adminScopeRepository.findByAdminAccount("dev-admin"))
                .thenReturn(Collections.singletonList(scope("dev-admin", AdminScopeEntity.TYPE_DEPARTMENT, CENTER)));
        ScopeContext scope = scopeService.adminScope(user("dev-admin", User.ROLE_ADMIN, 0));
        assertTrue(scope.canViewOrg(COMPANY_A));
        assertFalse(scope.canManageOrg(COMPANY_A));
        assertTrue(scope.isNavOnlyOrg(COMPANY_A));
        assertTrue(scope.canManageOrg(CENTER));
        assertTrue(scope.canManageOrg(DEV));
        // 同级市场部不可见
        assertFalse(scope.canViewOrg(MARKET));
        assertFalse(scope.canManageOrg(MARKET));
        // 部门级管理员不拥有公司管理权
        assertFalse(scope.canManageCompany(COMPANY_A));
        // 范围祖先路径可见
        assertTrue(scope.getVisibleOrgIds().contains(COMPANY_A));
        assertTrue(scope.getVisibleCompanyIds().contains(COMPANY_A));
    }

    @Test
    void multipleScopesAreUnion() {
        when(adminScopeRepository.findByAdminAccount("multi"))
                .thenReturn(Arrays.asList(
                        scope("multi", AdminScopeEntity.TYPE_DEPARTMENT, DEV),
                        scope("multi", AdminScopeEntity.TYPE_DEPARTMENT, MARKET)));
        ScopeContext scope = scopeService.adminScope(user("multi", User.ROLE_ADMIN, 0));
        // 多个部门范围取并集
        assertTrue(scope.canManageOrg(DEV));
        assertTrue(scope.canManageOrg(MARKET));
        // 两个部门共同的祖先只是导航节点，不因“有子部门被授权”而获得管理权
        assertTrue(scope.canViewOrg(CENTER));
        assertFalse(scope.canManageOrg(CENTER));
        assertFalse(scope.canManageOrg(COMPANY_A));
    }

    @Test
    void danglingScopeIsIgnored() {
        when(adminScopeRepository.findByAdminAccount("dangling"))
                .thenReturn(Collections.singletonList(scope("dangling", AdminScopeEntity.TYPE_DEPARTMENT, 999)));
        ScopeContext scope = scopeService.adminScope(user("dangling", User.ROLE_ADMIN, 0));
        assertFalse(scope.canManageOrg(999));
        assertFalse(scope.canViewOrg(COMPANY_A));
    }

    @Test
    void clientVisibilityAllKeepsLegacyBehaviour() {
        when(systemConfigRepository.findById(SystemConfigEntity.KEY_CLIENT_VISIBILITY))
                .thenReturn(Optional.of(new SystemConfigEntity(
                        SystemConfigEntity.KEY_CLIENT_VISIBILITY, SystemConfigEntity.VISIBILITY_ALL, 0)));
        ClientVisibility visibility = scopeService.clientVisibility("employee1");
        assertTrue(visibility.isAll());
        assertTrue(visibility.canViewOrg(COMPANY_B));
    }

    @Test
    void clientVisibilityOwnCompanyUsesActiveEmployments() {
        when(systemConfigRepository.findById(SystemConfigEntity.KEY_CLIENT_VISIBILITY))
                .thenReturn(Optional.of(new SystemConfigEntity(
                        SystemConfigEntity.KEY_CLIENT_VISIBILITY,
                        SystemConfigEntity.VISIBILITY_OWN_COMPANY, 0)));
        when(employmentRepository.findActiveCompanyIds("employee1"))
                .thenReturn(Collections.singletonList(COMPANY_A));
        ClientVisibility visibility = scopeService.clientVisibility("employee1");
        assertFalse(visibility.isAll());
        assertTrue(visibility.canViewOrg(COMPANY_A));
        assertTrue(visibility.canViewOrg(DEV));
        assertFalse(visibility.canViewOrg(COMPANY_B));
    }

    @Test
    void externalUserSeesNothingInOwnCompanyMode() {
        when(systemConfigRepository.findById(SystemConfigEntity.KEY_CLIENT_VISIBILITY))
                .thenReturn(Optional.of(new SystemConfigEntity(
                        SystemConfigEntity.KEY_CLIENT_VISIBILITY,
                        SystemConfigEntity.VISIBILITY_OWN_COMPANY, 0)));
        when(employmentRepository.findActiveCompanyIds(anyString())).thenReturn(Collections.emptyList());
        ClientVisibility visibility = scopeService.clientVisibility("external");
        assertFalse(visibility.isAll());
        assertFalse(visibility.canViewOrg(COMPANY_A));
        assertFalse(visibility.canViewCompany(COMPANY_A));
    }
}
