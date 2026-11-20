package cn.wildfirechat.org.jpa;

import javax.persistence.*;
import java.io.Serializable;
import java.util.Objects;

/**
 * 部门任职：员工在某公司某部门的任职。每名员工在同一家公司最多一个主部门（isPrimary=true）。
 */
@Entity
@IdClass(EmploymentDeptId.class)
@Table(name = "t_employment_dept", indexes = {
        @Index(name = "idx_emp_dept_department_status", columnList = "department_id, status"),
        @Index(name = "idx_emp_dept_employee_company", columnList = "employee_id, company_id"),
        @Index(name = "idx_emp_dept_company_status", columnList = "company_id, status")
})
public class EmploymentDeptEntity implements Serializable {

    public static final int STATUS_ACTIVE = 0;
    public static final int STATUS_LEFT = 1;

    @Id
    @Column(length = 64, name = "employee_id")
    public String employeeId;

    @Id
    @Column(name = "department_id")
    public int departmentId;

    @Column(name = "company_id")
    public int companyId;

    @Column(name = "is_primary")
    public boolean isPrimary;

    @Column
    public int sort;

    @Column
    public int status;

    @Column(name = "create_dt")
    public long createDt;

    @Column(name = "update_dt")
    public long updateDt;
}
