package cn.wildfirechat.org.jpa;

import javax.persistence.*;

/**
 * 管理员管理范围：把某个管理员账号授权到一家公司或一个部门。
 *
 * <p>范围在请求时动态展开（含未来新增的下级部门），不落库为固定 ID 集合。
 */
@Entity
@Table(name = "t_admin_scope", uniqueConstraints = {
        @UniqueConstraint(name = "uk_admin_scope",
                columnNames = {"admin_account", "scope_type", "organization_id"})
}, indexes = {@Index(name = "idx_admin_scope_org", columnList = "organization_id")})
public class AdminScopeEntity {

    public static final String TYPE_COMPANY = "company";
    public static final String TYPE_DEPARTMENT = "department";

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Column
    public long id;

    @Column(length = 64, name = "admin_account")
    public String adminAccount;

    @Column(length = 16, name = "scope_type")
    public String scopeType;

    @Column(name = "organization_id")
    public int organizationId;

    /** 是否包含下级部门；公司范围恒为 true */
    @Column(name = "include_children")
    public boolean includeChildren;

    @Column(length = 64)
    public String creator;

    @Column(name = "create_dt")
    public long createDt;
}
