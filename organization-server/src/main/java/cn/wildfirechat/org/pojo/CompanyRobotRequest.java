package cn.wildfirechat.org.pojo;

import java.util.List;

/** 公司机器人接口请求体 */
public class CompanyRobotRequest {
    public int companyId;
    /** 添加/删除时用 */
    public String robotId;
    /** 排序时用：按期望顺序排列的机器人ID */
    public List<String> robotIds;
}
