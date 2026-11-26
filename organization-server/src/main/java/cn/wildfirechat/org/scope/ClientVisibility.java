package cn.wildfirechat.org.scope;

import java.util.Collections;
import java.util.Set;

/**
 * 客户端（IM 用户）的可见性。
 *
 * <p>由「客户端可见性」配置 + 员工的有效任职公司决定，只影响客户端查询，与管理后台的管理范围无关。
 * 可见性按请求实时计算，因此配置调整后旧会话也不会继续看到已收回的数据。
 */
public class ClientVisibility {

    /** 全部可见（配置 all，保持升级前行为） */
    private final boolean all;
    private final Set<Integer> companyIds;
    private final Set<Integer> orgIds;

    private ClientVisibility(boolean all, Set<Integer> companyIds, Set<Integer> orgIds) {
        this.all = all;
        this.companyIds = companyIds;
        this.orgIds = orgIds;
    }

    public static ClientVisibility all() {
        return new ClientVisibility(true, Collections.emptySet(), Collections.emptySet());
    }

    public static ClientVisibility of(Set<Integer> companyIds, Set<Integer> orgIds) {
        return new ClientVisibility(false, companyIds, orgIds);
    }

    public boolean isAll() {
        return all;
    }

    public boolean canViewOrg(int orgId) {
        return all || orgIds.contains(orgId);
    }

    public boolean canViewCompany(int companyId) {
        return all || companyIds.contains(companyId);
    }

    public Set<Integer> getCompanyIds() {
        return companyIds;
    }

    public Set<Integer> getOrgIds() {
        return orgIds;
    }
}
