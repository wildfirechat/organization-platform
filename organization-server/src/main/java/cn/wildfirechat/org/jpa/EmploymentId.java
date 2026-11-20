package cn.wildfirechat.org.jpa;

import java.io.Serializable;
import java.util.Objects;

/** t_employment 的复合主键：员工 + 公司 */
public class EmploymentId implements Serializable {
    public String employeeId;
    public int companyId;

    public EmploymentId() {
    }

    public EmploymentId(String employeeId, int companyId) {
        this.employeeId = employeeId;
        this.companyId = companyId;
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) return true;
        if (!(o instanceof EmploymentId)) return false;
        EmploymentId that = (EmploymentId) o;
        return companyId == that.companyId && Objects.equals(employeeId, that.employeeId);
    }

    @Override
    public int hashCode() {
        return Objects.hash(employeeId, companyId);
    }
}
