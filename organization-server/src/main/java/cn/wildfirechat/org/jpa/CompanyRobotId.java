package cn.wildfirechat.org.jpa;

import java.io.Serializable;
import java.util.Objects;

/** t_company_robot 的复合主键：公司 + 机器人 */
public class CompanyRobotId implements Serializable {
    public int companyId;
    public String robotId;

    public CompanyRobotId() {
    }

    public CompanyRobotId(int companyId, String robotId) {
        this.companyId = companyId;
        this.robotId = robotId;
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) return true;
        if (!(o instanceof CompanyRobotId)) return false;
        CompanyRobotId that = (CompanyRobotId) o;
        return companyId == that.companyId && Objects.equals(robotId, that.robotId);
    }

    @Override
    public int hashCode() {
        return Objects.hash(companyId, robotId);
    }
}
