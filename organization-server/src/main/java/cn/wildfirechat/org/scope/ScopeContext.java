package cn.wildfirechat.org.scope;

import java.util.Collection;
import java.util.Collections;
import java.util.HashSet;
import java.util.Set;

/**
 * 管理员的已解析数据范围。
 *
 * <p>三个层次：
 * <ul>
 *   <li>{@code managedOrgIds}：可直接管理的组织（范围组织及其全部下级）；</li>
 *   <li>{@code visibleOrgIds}：可导航的组织 = 可管理组织 + 其祖先路径（祖先只读）；</li>
 *   <li>{@code managedCompanyIds} / {@code visibleCompanyIds}：公司级口径。</li>
 * </ul>
 * 平台管理员（超管/只读管理员）不展开集合，直接返回全局可见。
 */
public class ScopeContext {

    private final boolean platformAdmin;
    private final boolean readOnly;
    private final Set<Integer> managedOrgIds;
    private final Set<Integer> visibleOrgIds;
    private final Set<Integer> managedCompanyIds;
    private final Set<Integer> visibleCompanyIds;

    private ScopeContext(boolean platformAdmin, boolean readOnly,
                         Set<Integer> managedOrgIds, Set<Integer> visibleOrgIds,
                         Set<Integer> managedCompanyIds, Set<Integer> visibleCompanyIds) {
        this.platformAdmin = platformAdmin;
        this.readOnly = readOnly;
        this.managedOrgIds = managedOrgIds;
        this.visibleOrgIds = visibleOrgIds;
        this.managedCompanyIds = managedCompanyIds;
        this.visibleCompanyIds = visibleCompanyIds;
    }

    public static ScopeContext platform(boolean readOnly) {
        return new ScopeContext(true, readOnly,
                Collections.emptySet(), Collections.emptySet(),
                Collections.emptySet(), Collections.emptySet());
    }

    public static ScopeContext of(boolean readOnly,
                                  Set<Integer> managedOrgIds, Set<Integer> visibleOrgIds,
                                  Set<Integer> managedCompanyIds, Set<Integer> visibleCompanyIds) {
        return new ScopeContext(false, readOnly,
                managedOrgIds, visibleOrgIds, managedCompanyIds, visibleCompanyIds);
    }

    public static ScopeContext empty() {
        return of(false, Collections.emptySet(), Collections.emptySet(),
                Collections.emptySet(), Collections.emptySet());
    }

    public boolean isPlatformAdmin() {
        return platformAdmin;
    }

    public boolean isReadOnly() {
        return readOnly;
    }

    public boolean canManageOrg(int orgId) {
        return !readOnly && (platformAdmin || managedOrgIds.contains(orgId));
    }

    public boolean canViewOrg(int orgId) {
        return platformAdmin || visibleOrgIds.contains(orgId);
    }

    /** 可见但不可管理（祖先导航节点） */
    public boolean isNavOnlyOrg(int orgId) {
        return !platformAdmin && visibleOrgIds.contains(orgId) && !managedOrgIds.contains(orgId);
    }

    public boolean canManageCompany(int companyId) {
        return !readOnly && (platformAdmin || managedCompanyIds.contains(companyId));
    }

    public boolean canViewCompany(int companyId) {
        return platformAdmin || visibleCompanyIds.contains(companyId);
    }

    public Set<Integer> getManagedOrgIds() {
        return managedOrgIds;
    }

    public Set<Integer> getVisibleOrgIds() {
        return visibleOrgIds;
    }

    /**
     * 导入执行阶段会先创建新部门，再往新部门里导入员工；这些新部门是在管理员可管理的父节点下
     * 创建的（预检已保证），但当前 ScopeContext 是导入开始前计算的，不包含新建组织ID。
     * 这里为新建组织追加管理权限，避免“首次导入失败、第二次才成功”。
     */
    public ScopeContext withAdditionalManagedOrgs(Collection<Integer> orgIds) {
        if (platformAdmin || readOnly || orgIds == null || orgIds.isEmpty()) {
            return this;
        }
        Set<Integer> managed = new HashSet<>(managedOrgIds);
        managed.addAll(orgIds);
        Set<Integer> visible = new HashSet<>(visibleOrgIds);
        visible.addAll(orgIds);
        return of(false, managed, visible, managedCompanyIds, visibleCompanyIds);
    }

    public Set<Integer> getManagedCompanyIds() {
        return managedCompanyIds;
    }

    public Set<Integer> getVisibleCompanyIds() {
        return visibleCompanyIds;
    }
}
