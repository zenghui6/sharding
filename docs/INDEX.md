# 文档索引

| 目录 | 说明 |
|------|------|
| [sharding-middleware-spec.md](sharding-middleware-spec.md) | MySQL 数据分片中间件技术方案 — 从零构建分片中间件的完整设计文档 |

## MySQL 数据分片中间件技术方案
- 文件：`sharding-middleware-spec.md`
- 摘要：描述如何从零构建一个类似 ShardingSphere-JDBC 的 MySQL 数据分片中间件，聚焦单表 DML/DQL + 分页的 SQL 路由与改写
- 大纲：概述 / 整体架构 / SQL 解析引擎 / 分片模型 / 配置模型 / 核心流水线详解 / 运行时管理 / 扩展机制 / 端到端示例 / 限制与范围
