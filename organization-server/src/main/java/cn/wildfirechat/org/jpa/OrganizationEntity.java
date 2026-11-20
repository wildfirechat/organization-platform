package cn.wildfirechat.org.jpa;

import javax.persistence.*;
import java.io.Serializable;

@Entity
@Table(name = "t_organization", indexes = {@Index(columnList = "parent_id"), @Index(columnList = "manager_id"), @Index(columnList = "name")})
public class OrganizationEntity implements Serializable {
	@Id
	@GeneratedValue(strategy = GenerationType.IDENTITY)
	@Column
	public int id;

	@Column(name = "parent_id")
	public int parentId;

	@Column(length = 64, name = "manager_id")
	public String managerId;

	@Column(length = 64)
	public String name;

	@Column(length = 1024)
	public String description;

	@Column(length = 1024, name = "portrait_url")
	public String portraitUrl;

	@Column(length = 64)
	public String tel;

	@Column(length = 1024)
	public String office;

	@Column(length = 64, name = "group_id")
	public String groupId;

	@Column(name = "member_count")
	public int memberCount;

	@Column
	public int sort;

	@Column(name = "update_dt")
	public long updateDt;

	@Column(name = "create_dt")
	public long createDt;

	/** 所属公司：根节点（公司）为自己，部门为所在公司的根节点 ID。用于多公司数据权限过滤。 */
	@Column(name = "company_id", nullable = false, columnDefinition = "integer default 0")
	public int companyId;

	/** 0 公司 / 1 部门（由 parentId 派生，冗余存储便于查询与范围计算） */
	@Column(name = "org_type", nullable = false, columnDefinition = "integer default 1")
	public int orgType;

	/** 0 正常 / 1 停用。停用后禁止新增/调整，客户端是否可见由可见性配置决定。 */
	@Column(nullable = false, columnDefinition = "integer default 0")
	public int status;

	public static final int TYPE_COMPANY = 0;
	public static final int TYPE_DEPARTMENT = 1;

	public static final int STATUS_NORMAL = 0;
	public static final int STATUS_DISABLED = 1;

	@Transient
	public boolean hasChildren;

	/** 仅用于读取的标记：该组织只是范围祖先，仅返回导航字段 */
	@Transient
	public boolean navOnly;
}
