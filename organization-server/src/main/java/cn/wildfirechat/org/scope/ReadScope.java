package cn.wildfirechat.org.scope;

import java.util.Set;

/**
 * 读接口的统一范围抽象：管理后台走管理范围，客户端走可见性。
 *
 * <p>两者规则不同但形状一致，服务层用 {@link #resolveReadScope()} 拿到的实例做过滤，
 * 避免每个查询接口写两套分支。
 */
public class ReadScope {

    private final boolean all;
    private final Set<Integer> viewOrgIds;
    private final Set<Integer> readMemberOrgIds;
    private final Set<Integer> queryOrgIds;

    private ReadScope(boolean all, Set<Integer> viewOrgIds, Set<Integer> readMemberOrgIds, Set<Integer> queryOrgIds) {
        this.all = all;
        this.viewOrgIds = viewOrgIds;
        this.readMemberOrgIds = readMemberOrgIds;
        this.queryOrgIds = queryOrgIds;
    }

    /** 全局可见（超管 / 只读管理员 / 客户端 all 模式） */
    public static ReadScope all() {
        return new ReadScope(true, null, null, null);
    }

    public static ReadScope of(Set<Integer> viewOrgIds, Set<Integer> readMemberOrgIds, Set<Integer> queryOrgIds) {
        return new ReadScope(false, viewOrgIds, readMemberOrgIds, queryOrgIds);
    }

    public boolean isAll() {
        return all;
    }

    /** 能否查看该组织的基础信息（含祖先导航节点） */
    public boolean canViewOrg(int orgId) {
        return all || (viewOrgIds != null && viewOrgIds.contains(orgId));
    }

    /** 能否查看该组织的人员/领导/人数/使用情况（祖先导航节点为 false） */
    public boolean canReadOrgMembers(int orgId) {
        return all || (readMemberOrgIds != null && readMemberOrgIds.contains(orgId));
    }

    /** 跨组织查询时要注入的组织 ID 集合；{@code null} 表示不限制 */
    public Set<Integer> queryOrgIds() {
        return all ? null : queryOrgIds;
    }
}
