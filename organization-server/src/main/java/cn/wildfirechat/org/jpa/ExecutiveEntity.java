package cn.wildfirechat.org.jpa;

import javax.persistence.Column;
import javax.persistence.Entity;
import javax.persistence.Id;
import javax.persistence.IdClass;
import javax.persistence.Table;
import java.io.Serializable;

/**
 * 高管名单（按公司管理）。一个员工在每家公司可以分别标记为高管。
 *
 * <p>注意：v1 的 t_executive 是 employee_id 单主键的全局表，本版本不迁移历史数据：
 * 升级前需要删除/重建旧的 t_executive 表（列：employee_id, company_id, created_at）。
 */
@Entity
@Table(name = "t_executive")
@IdClass(ExecutiveId.class)
public class ExecutiveEntity implements Serializable {

    @Id
    @Column(name = "employee_id", length = 64)
    public String employeeId;

    /** 所属公司：t_organization 中 parent_id=0 的公司根节点ID */
    @Id
    @Column(name = "company_id")
    public int companyId;

    @Column(name = "created_at")
    public long createdAt;
}
