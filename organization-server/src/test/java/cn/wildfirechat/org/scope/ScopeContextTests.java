package cn.wildfirechat.org.scope;

import org.junit.jupiter.api.Test;

import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 范围模型的核心语义测试：默认拒绝、祖先只读、平台全量、只读管理员。
 */
class ScopeContextTests {

    private Set<Integer> set(Integer... values) {
        return new HashSet<>(Arrays.asList(values));
    }

    @Test
    void platformAdminCanManageEverything() {
        ScopeContext scope = ScopeContext.platform(false);
        assertTrue(scope.isPlatformAdmin());
        assertFalse(scope.isReadOnly());
        assertTrue(scope.canManageOrg(999));
        assertTrue(scope.canViewOrg(999));
        assertTrue(scope.canManageCompany(888));
        assertFalse(scope.isNavOnlyOrg(999));
    }

    @Test
    void viewerIsPlatformButReadOnly() {
        ScopeContext scope = ScopeContext.platform(true);
        assertTrue(scope.isPlatformAdmin());
        assertTrue(scope.isReadOnly());
        assertTrue(scope.canViewOrg(123));
        assertFalse(scope.canManageOrg(123));
        assertFalse(scope.canManageCompany(1));
    }

    @Test
    void emptyScopeDeniesEverything() {
        ScopeContext scope = ScopeContext.empty();
        assertFalse(scope.isPlatformAdmin());
        assertFalse(scope.canViewOrg(1));
        assertFalse(scope.canManageOrg(1));
        assertFalse(scope.canViewCompany(1));
    }

    @Test
    void additionalManagedOrgsExtendNonPlatformScope() {
        ScopeContext base = ScopeContext.of(false, set(10), set(1, 10), set(), set(1));
        ScopeContext extended = base.withAdditionalManagedOrgs(Arrays.asList(101, 102));

        assertTrue(extended.canManageOrg(101));
        assertTrue(extended.canManageOrg(102));
        assertTrue(extended.canViewOrg(101));
        // 原范围对象不被修改
        assertFalse(base.canManageOrg(101));
        // 原有范围仍然有效
        assertTrue(extended.canManageOrg(10));
    }

    @Test
    void additionalManagedOrgsDoesNotAffectPlatformOrReadOnly() {
        ScopeContext platform = ScopeContext.platform(false);
        assertSame(platform, platform.withAdditionalManagedOrgs(Collections.singletonList(1)));
        ScopeContext viewer = ScopeContext.platform(true);
        assertSame(viewer, viewer.withAdditionalManagedOrgs(Collections.singletonList(1)));
    }

    @Test
    void managedAndAncestorAreDistinguished() {
        ScopeContext scope = ScopeContext.of(false,
                set(10, 100), set(1, 10, 100), set(), set(1));
        // 祖先只读
        assertTrue(scope.canViewOrg(1));
        assertFalse(scope.canManageOrg(1));
        assertTrue(scope.isNavOnlyOrg(1));
        // 范围内可管理
        assertTrue(scope.canManageOrg(10));
        assertFalse(scope.isNavOnlyOrg(10));
        // 无关组织不可见
        assertFalse(scope.canViewOrg(11));
        assertFalse(scope.canManageOrg(11));
        assertFalse(scope.isNavOnlyOrg(11));
        // 部门级管理员不能管理公司
        assertFalse(scope.canManageCompany(1));
        assertTrue(scope.canViewCompany(1));
    }

    @Test
    void readScopeForAdminHidesMembersOfAncestors() {
        ScopeContext scope = ScopeContext.of(false,
                set(10, 100), set(1, 10, 100), Collections.emptySet(), set(1));
        ReadScope readScope = ScopeService.readScopeOf(scope);
        assertFalse(readScope.isAll());
        assertTrue(readScope.canViewOrg(1));
        // 祖先导航节点不能读人员
        assertFalse(readScope.canReadOrgMembers(1));
        assertTrue(readScope.canReadOrgMembers(10));
        assertTrue(readScope.canReadOrgMembers(100));
        assertFalse(readScope.canViewOrg(11));
        assertEquals(set(10, 100), readScope.queryOrgIds());
    }

    @Test
    void readScopeForPlatformAdminIsAll() {
        ReadScope readScope = ScopeService.readScopeOf(ScopeContext.platform(false));
        assertTrue(readScope.isAll());
        assertNull(readScope.queryOrgIds());
        assertTrue(readScope.canReadOrgMembers(999));
    }

    @Test
    void readScopeForClientVisibility() {
        ReadScope all = ScopeService.readScopeOf(ClientVisibility.all());
        assertTrue(all.isAll());

        ReadScope own = ScopeService.readScopeOf(ClientVisibility.of(set(1), set(1, 10, 100)));
        assertFalse(own.isAll());
        assertTrue(own.canViewOrg(10));
        assertTrue(own.canReadOrgMembers(100));
        assertFalse(own.canViewOrg(2));
    }
}
