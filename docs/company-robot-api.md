# 公司机器人列表接口

机器人列表按**公司维度**维护：同一机器人可以出现在多个公司的列表里，每个公司有自己的顺序。
数据表 `t_company_robot`：

```sql
create table t_company_robot (
  company_id   int not null,
  robot_id     varchar(64) not null,
  robot_name   varchar(128),
  portrait_url varchar(1024),
  sort         int,
  created_at   bigint,
  primary key (company_id, robot_id)
);
```

`company_id` 为公司根节点 ID（`t_organization.parent_id = 0`）。

## 管理后台接口（需管理员登录，`/api/admin/**`）

| 接口 | 说明 |
| --- | --- |
| `POST /api/admin/company_robots/list` | 分页列表，body `{"companyId": 1, "page": 0, "count": 20}`，按 sort 升序 |
| `POST /api/admin/company_robots/add` | 添加，body `{"companyId": 1, "robotId": "FireRobot"}` |
| `POST /api/admin/company_robots/delete` | 删除，body `{"companyId": 1, "robotId": "FireRobot"}` |
| `POST /api/admin/company_robots/ids` | 该公司全量有序机器人ID（拖拽排序时用），body `{"companyId": 1}` |
| `POST /api/admin/company_robots/sort` | 排序，body `{"companyId": 1, "robotIds": ["r2", "r1"]}`，需要传全量顺序 |

添加规则：

- 机器人 ID 必须能在 IM 中查到，且用户类型必须是机器人（type=1）；
- 查不到返回 `code=16`，message 为 `没有找到机器人 <robotId>`；
- 已在该公司列表中返回 `code=17`（已存在）；
- 添加成功返回机器人信息，`robotName` 为添加时的名称快照。

列表接口返回分页对象：

```json
{
  "companyId": 1,
  "page": 0,
  "count": 20,
  "totalCount": 235,
  "totalPages": 12,
  "contents": [ ... ]
}
```

`count` 最大 200，默认 20。页面改为服务端分页后，拖拽排序只改变当前页内的顺序；
提交 `/sort` 时用 `/ids` 拿到的全量顺序替换当前页区间，保证总顺序正确。

排序接口按传入 `robotIds` 的顺序重写 sort（从 1 开始），要求传入的集合与当前列表完全一致。

## 客户端接口

```http
POST /api/company/robots
Content-Type: application/json
authToken: <客户端登录 token>

{"companyId": 1}
```

返回（按 sort 升序）：

```json
{
  "code": 0,
  "message": "success",
  "result": [
    {
      "companyId": 1,
      "robotId": "FireRobot",
      "robotName": "小火",
      "portraitUrl": "http://cdn2.wildfirechat.cn/robot.png",
      "sort": 1,
      "createdAt": 1795699697759
    }
  ]
}
```

客户端可见性遵循「客户端设置」里的可见性配置：`all` 模式可查任意公司；`own_company` 模式只能查自己任职的公司，
超出范围返回 `code=14`（没有权限）。
