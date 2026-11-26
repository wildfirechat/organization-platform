package cn.wildfirechat.org.jpa;

import java.io.Serializable;
import java.util.Objects;

/** t_executive 的复合主键：员工 + 公司（组织根节点ID） */
public class ExecutiveId implements Serializable {
    public String employeeId;
    public int companyId;

    public ExecutiveId() {
    }

    public ExecutiveId(String employeeId, int companyId) {
        this.employeeId = employeeId;
        this.companyId = companyId;
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) return true;
        if (!(o instanceof ExecutiveId)) return false;
        ExecutiveId that = (ExecutiveId) o;
        return companyId == that.companyId && Objects.equals(employeeId, that.employeeId);
    }

    @Override
    public int hashCode() {
        return Objects.hash(employeeId, companyId);
    }
}
