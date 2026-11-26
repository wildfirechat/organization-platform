package cn.wildfirechat.org.pojo;

import java.util.List;

/** 公司机器人接口请求体 */
public class CompanyRobotRequest {
    public int companyId;
    /** 添加/删除时用 */
    public String robotId;
    /** 排序时用：按期望顺序排列的机器人ID */
    public List<String> robotIds;
    /** 管理端列表分页：页码从0开始 */
    public int page;
    /** 管理端列表分页：每页条数，默认20 */
    public int count;
}
