package cn.wildfirechat.org.jpa;

import javax.persistence.*;
import java.io.Serializable;

/**
 * 雇佣关系：员工在某一家公司的任职。公司级属性（职位、工号、入职时间等）保存在这里，
 * 部门级属性（是否主部门、部门内排序）保存在 {@link EmploymentDeptEntity}。
 *
 * <p>这是多公司改造后的权威数据源；{@code t_employee} 只保留全局个人资料，
 * {@code t_relationship} 继续只承担组织树/祖先查询。
 */
@Entity
@IdClass(EmploymentId.class)
@Table(name = "t_employment", indexes = {
        @Index(name = "idx_employment_company_status", columnList = "company_id, status"),
        @Index(name = "idx_employment_employee_status", columnList = "employee_id, status"),
        @Index(name = "idx_employment_job_number", columnList = "job_number")
})
public class EmploymentEntity implements Serializable {

    /** 任职状态：在职 */
    public static final int STATUS_ACTIVE = 0;
    /** 任职状态：离职（软删，保留历史） */
    public static final int STATUS_LEFT = 1;

    @Id
    @Column(length = 64, name = "employee_id")
    public String employeeId;

    @Id
    @Column(name = "company_id")
    public int companyId;

    @Column(length = 512)
    public String title;

    @Column
    public int level;

    @Column(length = 64, name = "job_number")
    public String jobNumber;

    @Column(length = 16, name = "join_time")
    public String joinTime;

    @Column
    public int type;

    @Column(length = 1024)
    public String office;

    @Column(length = 64)
    public String ext;

    @Column(length = 64)
    public String city;

    /** 任职状态，见 {@link #STATUS_ACTIVE} / {@link #STATUS_LEFT} */
    @Column
    public int status;

    @Column(name = "start_dt")
    public long startDt;

    @Column(name = "end_dt")
    public long endDt;

    @Column(name = "create_dt")
    public long createDt;

    @Column(name = "update_dt")
    public long updateDt;
}
