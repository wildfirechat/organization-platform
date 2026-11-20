package cn.wildfirechat.org.jpa;

import java.io.Serializable;
import java.util.Objects;

/** t_employment_dept 的复合主键：员工 + 部门 */
public class EmploymentDeptId implements Serializable {
    public String employeeId;
    public int departmentId;

    public EmploymentDeptId() {
    }

    public EmploymentDeptId(String employeeId, int departmentId) {
        this.employeeId = employeeId;
        this.departmentId = departmentId;
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) return true;
        if (!(o instanceof EmploymentDeptId)) return false;
        EmploymentDeptId that = (EmploymentDeptId) o;
        return departmentId == that.departmentId && Objects.equals(employeeId, that.employeeId);
    }

    @Override
    public int hashCode() {
        return Objects.hash(employeeId, departmentId);
    }
}
