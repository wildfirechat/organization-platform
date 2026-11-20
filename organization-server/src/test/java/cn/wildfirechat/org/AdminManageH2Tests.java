package cn.wildfirechat.org;

import cn.wildfirechat.org.exception.ScopeDeniedException;
import cn.wildfirechat.org.jpa.AdminScopeEntity;
import cn.wildfirechat.org.jpa.User;
import cn.wildfirechat.org.pojo.*;
import org.junit.jupiter.api.Test;
import org.springframework.transaction.annotation.Transactional;

import java.util.Arrays;
import java.util.Collections;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 管理员账号与授权管理测试（H2 + 模拟超管主体）。
 *
 * <p>覆盖：创建/修改/停用/删除管理员、范围授权、最后一名超管保护、不能操作自己、
 * 重置密码、客户端可见性配置与版本号、公司创建（仅超管）、按范围列出公司、me 接口。
 */
class AdminManageH2Tests extends H2IntegrationTestSupport {

    private static final String SUPER = "admin";

    private AdminSaveRequest adminRequest(String account, String password, String role) {
        AdminSaveRequest request = new AdminSaveRequest();
        request.account = account;
        request.password = password;
        request.role = role;
        request.status = 0;
        return request;
    }

    private AdminScopeInput scopeInput(int organizationId) {
        AdminScopeInput input = new AdminScopeInput();
        input.organizationId = organizationId;
        input.includeChildren = true;
        return input;
    }

    @Test
    @Transactional
    void createAdminWithScopesAndList() {
        OrganizationEntityTestSupport.Company company = new OrganizationEntityTestSupport.Company(createCompany("管理员测试公司"));
        OrganizationEntityTestSupport.Department dept = new OrganizationEntityTestSupport.Department(
                createDepartment("研发部", company.id));
        bindAdmin(SUPER, true);

        AdminSaveRequest request = adminRequest("new_admin", "123456", User.ROLE_ADMIN);
        request.scopes = Collections.singletonList(scopeInput(dept.id));
        RestResult created = adminManageService.saveAdmin(request);
        assertEquals(RestResult.RestCode.SUCCESS.code, created.getCode(),
                () -> "创建管理员失败：" + created.getMessage());

        User user = userRepository.findByAccount("new_admin").orElseThrow(IllegalStateException::new);
        assertEquals(User.ROLE_ADMIN, user.getRole());
        assertEquals(0, user.getStatus());
        List<AdminScopeEntity> scopes = adminScopeRepository.findByAdminAccount("new_admin");
        assertEquals(1, scopes.size());
        assertEquals(dept.id, scopes.get(0).organizationId);
        assertTrue(scopes.get(0).includeChildren);

        @SuppressWarnings("unchecked")
        List<AdminPojo> admins = (List<AdminPojo>) adminManageService.listAdmins().getResult();
        AdminPojo pojo = admins.stream().filter(a -> "new_admin".equals(a.account)).findFirst().orElseThrow(IllegalStateException::new);
        assertEquals(1, pojo.scopes.size());
        assertEquals("研发部", pojo.scopes.get(0).organizationName);
        assertEquals("管理员测试公司", pojo.scopes.get(0).companyName);
    }

    @Test
    @Transactional
    void promoteAdminToSuperAdminClearsScopes() {
        createCompany("角色测试公司");
        bindAdmin(SUPER, true);
        AdminSaveRequest request = adminRequest("promote_me", "123456", User.ROLE_ADMIN);
        request.scopes = Collections.singletonList(scopeInput(organizationEntityRepository.findRootEntity().get(0).id));
        assertEquals(0, adminManageService.saveAdmin(request).getCode());

        AdminSaveRequest promote = adminRequest("promote_me", null, User.ROLE_SUPER_ADMIN);
        assertEquals(0, adminManageService.saveAdmin(promote).getCode());
        assertEquals(User.ROLE_SUPER_ADMIN, userRepository.findByAccount("promote_me").get().getRole());
        assertTrue(adminScopeRepository.findByAdminAccount("promote_me").isEmpty());
    }

    @Test
    @Transactional
    void cannotDisableOrDeleteTheLastSuperAdmin() {
        bindAdmin(SUPER, true);

        // 降级最后一名可用超管
        AdminSaveRequest demote = adminRequest(SUPER, null, User.ROLE_ADMIN);
        assertEquals(RestResult.RestCode.ERROR_LAST_SUPER_ADMIN.code,
                adminManageService.saveAdmin(demote).getCode());

        // 停用自己（最后一名超管）
        AdminSaveRequest disable = adminRequest(SUPER, null, User.ROLE_SUPER_ADMIN);
        disable.status = 1;
        int disableCode = adminManageService.saveAdmin(disable).getCode();
        assertTrue(disableCode == RestResult.RestCode.ERROR_LAST_SUPER_ADMIN.code
                        || disableCode == RestResult.RestCode.ERROR_CANNOT_DELETE_SELF.code,
                "停用最后一名超管必须被拒绝，实际 code=" + disableCode);

        // 删除自己
        AdminSaveRequest delete = adminRequest(SUPER, null, null);
        assertEquals(RestResult.RestCode.ERROR_CANNOT_DELETE_SELF.code,
                adminManageService.deleteAdmin(delete).getCode());

        // 存在第二名可用超管时，允许降级其中一名
        assertEquals(0, adminManageService.saveAdmin(
                adminRequest("second_super", "123456", User.ROLE_SUPER_ADMIN)).getCode());
        assertEquals(0, adminManageService.saveAdmin(
                adminRequest("second_super", null, User.ROLE_ADMIN)).getCode());
    }

    @Test
    @Transactional
    void resetPasswordChangesPasswordHash() {
        bindAdmin(SUPER, true);
        assertEquals(0, adminManageService.saveAdmin(
                adminRequest("pwd_admin", "123456", User.ROLE_ADMIN)).getCode());
        String before = userRepository.findByAccount("pwd_admin").get().getPasswordMd5();

        AdminSaveRequest reset = adminRequest("pwd_admin", "654321", null);
        assertEquals(0, adminManageService.resetPassword(reset).getCode());
        String after = userRepository.findByAccount("pwd_admin").get().getPasswordMd5();
        assertNotEquals(before, after);
        assertNotNull(userRepository.findByAccount("pwd_admin").get().getSalt());
    }

    @Test
    @Transactional
    void scopesCanOnlyBeSetForNormalAdminRole() {
        bindAdmin(SUPER, true);
        AdminSaveRequest request = adminRequest(SUPER, null, User.ROLE_SUPER_ADMIN);
        request.scopes = Collections.singletonList(scopeInput(1));
        assertEquals(RestResult.RestCode.ERROR_INVALID_PARAMETER.code,
                adminManageService.setAdminScopes(request).getCode());
    }

    @Test
    @Transactional
    void scopeAssignmentRejectsUnknownOrganization() {
        createCompany("授权校验公司");
        bindAdmin(SUPER, true);
        assertEquals(0, adminManageService.saveAdmin(
                adminRequest("scope_admin", "123456", User.ROLE_ADMIN)).getCode());

        AdminSaveRequest request = adminRequest("scope_admin", null, User.ROLE_ADMIN);
        request.scopes = Collections.singletonList(scopeInput(999999));
        assertThrows(ScopeDeniedException.class, () -> adminManageService.setAdminScopes(request));
    }

    @Test
    @Transactional
    void clientVisibilityConfigAndOrgVersion() {
        bindAdmin(SUPER, true);
        long versionBefore = systemConfigService.getOrgVersion();

        ClientVisibilityPojo current = (ClientVisibilityPojo) adminManageService.getClientVisibility().getResult();
        assertEquals("all", current.visibility);

        ClientVisibilityPojo request = new ClientVisibilityPojo();
        request.visibility = "own_company";
        ClientVisibilityPojo updated = (ClientVisibilityPojo) adminManageService.setClientVisibility(request).getResult();
        assertEquals("own_company", updated.visibility);
        assertTrue(updated.orgVersion > versionBefore);

        // 非法值回落到 all
        ClientVisibilityPojo invalid = new ClientVisibilityPojo();
        invalid.visibility = "unknown";
        assertEquals("all", ((ClientVisibilityPojo) adminManageService.setClientVisibility(invalid).getResult()).visibility);
    }

    @Test
    @Transactional
    void onlySuperAdminCanCreateCompany() {
        OrganizationEntityTestSupport.Company existing = new OrganizationEntityTestSupport.Company(createCompany("既有公司"));
        createAdminUser("normal_admin", User.ROLE_ADMIN, 0);
        grantScope("normal_admin", existing.id);
        bindAdmin("normal_admin", true);

        CompanySaveRequest request = new CompanySaveRequest();
        request.name = "普通管理员想建的公司";
        assertThrows(ScopeDeniedException.class, () -> adminManageService.createCompany(request));

        bindAdmin(SUPER, true);
        long versionBefore = systemConfigService.getOrgVersion();
        RestResult created = adminManageService.createCompany(request);
        assertEquals(0, created.getCode());
        int newCompanyId = (Integer) created.getResult();
        organizationTreeCache.invalidate();
        cn.wildfirechat.org.jpa.OrganizationEntity company = organizationEntityRepository
                .findById(newCompanyId).orElseThrow(IllegalStateException::new);
        assertEquals(0, company.parentId);
        assertEquals(newCompanyId, company.companyId);
        assertEquals(0, company.orgType);
        assertTrue(systemConfigService.getOrgVersion() > versionBefore);
    }

    @Test
    @Transactional
    void listCompaniesIsScoped() {
        OrganizationEntityTestSupport.Company companyA = new OrganizationEntityTestSupport.Company(createCompany("公司A"));
        OrganizationEntityTestSupport.Department dev = new OrganizationEntityTestSupport.Department(
                createDepartment("研发部", companyA.id));
        createCompany("公司B");

        createAdminUser("dept_admin", User.ROLE_ADMIN, 0);
        grantScope("dept_admin", dev.id);
        bindAdmin("dept_admin", true);

        @SuppressWarnings("unchecked")
        List<OrganizationPojo> scoped = (List<OrganizationPojo>) adminManageService.listCompanies().getResult();
        assertEquals(1, scoped.size());
        assertEquals(companyA.id, scoped.get(0).id);

        bindAdmin(SUPER, true);
        @SuppressWarnings("unchecked")
        List<OrganizationPojo> all = (List<OrganizationPojo>) adminManageService.listCompanies().getResult();
        assertEquals(2, all.size());
    }

    @Test
    @Transactional
    void meReturnsRoleAndScopes() {
        OrganizationEntityTestSupport.Company company = new OrganizationEntityTestSupport.Company(createCompany("me 测试公司"));
        OrganizationEntityTestSupport.Department dept = new OrganizationEntityTestSupport.Department(
                createDepartment("研发部", company.id));
        createAdminUser("me_admin", User.ROLE_ADMIN, 0);
        grantScope("me_admin", dept.id);
        bindAdmin("me_admin", true);

        AdminPojo me = (AdminPojo) adminManageService.me().getResult();
        assertEquals("me_admin", me.account);
        assertEquals(User.ROLE_ADMIN, me.role);
        assertFalse(me.superAdmin);
        assertFalse(me.readOnly);
        assertEquals(1, me.scopes.size());

        bindAdmin(SUPER, true);
        AdminPojo superMe = (AdminPojo) adminManageService.me().getResult();
        assertTrue(superMe.superAdmin);
    }

    @Test
    @Transactional
    void viewerCannotManageAdmins() {
        createAdminUser("readonly_admin", User.ROLE_VIEWER, 0);
        bindAdmin("readonly_admin", true);
        assertThrows(ScopeDeniedException.class, () -> adminManageService.listAdmins());
        assertThrows(ScopeDeniedException.class,
                () -> adminManageService.saveAdmin(adminRequest("x", "123456", User.ROLE_ADMIN)));
    }

    /** 仅用于简化测试里的“公司/部门”二元组 */
    static final class OrganizationEntityTestSupport {
        static final class Company {
            final int id;

            Company(cn.wildfirechat.org.jpa.OrganizationEntity entity) {
                this.id = entity.id;
            }
        }

        static final class Department {
            final int id;

            Department(cn.wildfirechat.org.jpa.OrganizationEntity entity) {
                this.id = entity.id;
            }
        }
    }
}
