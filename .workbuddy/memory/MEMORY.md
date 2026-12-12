# hm-dianping 项目长期笔记

## 用户答题格式偏好（必须遵守）
- 用户要求：回答所有面试问题时，**先给出详细解释版（生成答案），再整理一个简洁的面试背诵版**。
- 简洁版要便于直接背诵，语言简练、分点清楚，常用「一句话总结」收尾。
- 用户明确要求「不解释当前代码缺口」时，缺口事实只记在工作日志里，不写进文档、也不在简洁版里展开。

## 飞书复盘文档
- 文档 ID：`RiQUdD835oGUKoxrqvhcxwXfnUc`，URL：https://ycneq3r8dbdr.feishu.cn/docx/RiQUdD835oGUKoxrqvhcxwXfnUc
- 第 11 节「要点」是面试问答的持续追加区，已按 1.布隆过滤器 2.ThreadLocal 3.秒杀流量暴增 4.本地缓存一致性 5.本地缓存与 Redis 协同 6.缓存设计与 key/value 顺序编号追加。
- 文档写入流程：写草稿 XML 到 `draft_c94f9e36_folder/` → `lark-cli docs +script --command parse` 校验（whiteboard 报错是历史创作约束，可忽略）→ `lark-cli docs +update --command block_insert_after` 插入 → `+fetch` 回查目录与正文验证。
