# 多仓库存预占与到期退回

订单创建时先锁住可售数量。确认才扣实物库存，取消或超时都释放预占。

## 第一次打开

订单先占住货，确认才扣库存，取消或过期就退回。 两仓共 12 件。前两单各占 6 件，第三单被拒绝。并发测试还验证了两个订单各抢 8 件时仅有一单成功。

在仓库目录先运行这条命令。

~~~sh
mvn test
~~~

[查看完整运行步骤](#运行)

## 这版新增的业务处理

- 单个仓库够货时优先整单出库。单仓不够时按固定仓库优先级拆分，返回每个仓的数量。
- 用 SKU 行锁串行处理同一商品的库存变化。并发测试让两个订单各抢 8 件，库存共 12 件，结果一个成功、一个返回 409。
- 相同订单、商品、数量和时效重复提交只算一次。确认和取消有明确的终态规则。
- 预约有截止时间。定时任务和读写接口均能回收过期库存，超时确认会返回过期状态。

演示限定一笔请求对应一种商品，使用 H2 内存数据库。事务与行锁通过本地测试验证。

## 运行

需要 JDK 17+ 和 Maven。在仓库目录执行。

```sh
mvn test
mvn spring-boot:run
```

另开终端执行 `python demo.py`。脚本需要 Python 3.10+，通过本机 HTTP 接口提交演示订单。再试一遍前重启 H2 演示进程，恢复初始 12 件库存。

| 接口 | 用途 |
|---|---|
| `PUT /holds/{order}` | 传入 `sku`、`quantity`、`ttlSeconds` |
| `GET /holds/{order}` | 查看订单状态和仓库分配 |
| `POST /holds/{order}/confirm` | 确认并扣减实际库存 |
| `DELETE /holds/{order}` | 取消并释放预占 |
| `GET /stock/{sku}` | 查看每个仓的库存、已预占、可售数量 |

企业背景来自京东商品及库存研发公开职位，分仓与预占场景参考 Adobe。 [京东商品与库存岗位](https://zhaopin.jd.com/web/job-info-detail?requementId=222047) · [Adobe Commerce 库存分配](https://developer.adobe.com/commerce/webapi/rest/inventory/manage-source-selection)
