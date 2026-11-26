# Supervisor 架构改造设计方案(v1,已确认)

> 状态:**已确认,开工中**。确认决策(2026-11-05):① 发货策略 Agent 独立;② Supervisor 保留轻量对话记忆;③ 用户表持久化;④ 不保留 monolith 旧架构源码,直接切 supervisor;⑤ 模型审计**全记 + thread_id 分层**;⑥ SQLite 文件路径 `./data/`。
>
> 参考:LangChain 官方 subagents 文档(docs.langchain.com/oss/python/langchain/multi-agent/subagents)。

---

## 一、目标

1. **引入 Supervisor 层**:用户意图识别 + 路由转发。退货诉求 → Return Agent;查询类 → Query Agent;发货策略/天气 → Shipping Agent。
2. **查询/发货策略子 Agent 无状态**:不挂 checkpointer,每次只接收 query,直接返回文本,不维护对话记忆。
3. **HITL 不阻塞查询**:高价退货人工审核中断只存在于 Return Agent 子图内部,Supervisor 图**不暂停**——审核期间用户照样可以查订单/物流。
4. **双持久化**:ls-quickstart 的 LangGraph checkpointer 落 SQLite 文件;ds-system 的审核待办、用户表落 H2。两个服务重启后,退货流程可从断点继续。
5. **不影响现有功能**:对外接口契约(/api/out/agent/chat[/stream]、/resume、SSE 事件格式、interrupt 载荷字段)逐字段不变。

---

## 二、目标架构

```text
Supervisor Agent(有状态,SQLite 持久化)
  State: ChatAgentState(messages/session_id/audit_original_input)
  thread_id: {user_id}:{session_id}
  职责:意图识别、路由、对话记忆(含摘要)、向用户转达子 Agent 结果
  Middleware: OutModelAudit(layer=supervisor) → Summarization →
              Desensitize → SupervisorPrompt → ToolCallRepair
  工具(3 个 delegation tools,闭包绑定本 bundle 的子 Agent):
    ├─ delegate_query(query)            → Query Agent
    ├─ delegate_shipping_strategy(query)→ Shipping Agent
    └─ delegate_return_workflow(query)  → Return Agent

Query Agent(无状态,不挂 checkpointer)
  tools: query_order / query_logistics / query_user_orders / escalate_to_human
  thread_id: 无(每次调用全新上下文)

Shipping Agent(无状态,不挂 checkpointer)
  tools: get_weather / query_shipping / escalate_to_human

Return Agent(有状态,SQLite 持久化,独立 thread_id)
  thread_id: {user_id}:{session_id}:return
  tools: query_user_orders / check_return_rules / submit_return_application / escalate_to_human
  Middleware: OutModelAudit(layer=return) → Summarization →
              HumanInTheLoop(官方,per_call) → ToolTimeout →
              OrderAmount → Desensitize → SystemPrompt(现有全功能提示词) → ToolCallRepair
```

### 关键设计决策:HITL 中断只放在 Return Agent 内部

- Return Agent 内部保留**官方 HumanInTheLoopMiddleware**(submit_return_application 金额 > 1 万 → interrupt),与现状完全一致;
- delegation tool 拿到 Return Agent 的 `__interrupt__` 后**不向上抛中断**,而是返回一段"审核中"文本,由 Supervisor 模型转达用户;
- Supervisor 图始终不暂停 → 审核期间用户的查询消息正常路由,天然满足"不阻塞";
- Service 层在每轮 Supervisor 跑完后,检查 Return Agent 是否挂起审核(`pending_review_payload`),挂起则补发 `interrupt` SSE 事件(ds-system 契约不变);
- `/resume` 直接恢复 Return Agent(`resume_review(return_agent, return_cfg, decision)`),恢复后的最终回复作为 `/resume` 响应返回(ds-system 待办落 resultText,顾客端轮询渲染)。

**为什么不用"Supervisor 层再 interrupt 一次"**:已验证 langgraph `interrupt()` 的恢复值按任务内调用顺序匹配(`scratchpad.resume[idx]`),虽然技术上可行,但 Supervisor 暂停会挡住查询路由,与需求冲突;且双层中断恢复链路过长。内嵌方案恢复链最短、重启恢复最稳。

### 重启恢复路径(双服务重启后)

```text
ds-system(H2 待办) → 管理员点通过 → 现签申请人 JWT → POST /api/out/agent/resume
  → ls-quickstart 重建 bundle(工具按用户重连 MCP)
  → return_agent.aget_state(thread_id=user:session:return)   ← SQLite  checkpoint
  → 找到挂起的官方 tool_approval 中断
  → Command(resume={interrupt_id: decision}) → 跑完 → 最终回复
```

Supervisor 的 SQLite checkpoint 同期恢复对话记忆;Return Agent 的 checkpoint 恢复退货流程断点。两个图互不依赖对方存活。

---

## 三、领域模型

### ls-quickstart

| 模型 | 字段 | 说明 |
|---|---|---|
| `SupervisorState(ChatAgentState)` | 继承即可(messages/session_id/order_context/audit_original_input) | **不存对象、不存可推导字段**:return_thread_id 由纯函数 `return_thread_id(user_id, session_id)` 推导(state 要落 SQLite,存对象会破坏序列化) |
| `SupervisorBundle` | supervisor / return_agent / query_agent / shipping_agent / transport | registry 的缓存单元 |

工具分组常量(`subagents.py`):

```python
QUERY_TOOL_NAMES    = {"query_order", "query_logistics", "query_user_orders", "escalate_to_human"}
SHIPPING_TOOL_NAMES = {"get_weather", "query_shipping", "escalate_to_human"}
RETURN_TOOL_NAMES   = {"query_user_orders", "check_return_rules",
                       "submit_return_application", "escalate_to_human"}
```

普通用户(无退货工具)时:Return Agent 不构建,`delegate_return_workflow` 直接返回"普通用户暂不支持自助退货,建议转人工"引导文本(现有 REGULAR_USER_PROMPT 话术保留在 Query Agent 提示词里)。

### ds-system

`ReviewNotification`、`User` 两个现有 POJO 直接加 JPA 注解成为实体(沿用 AuditLog 先例:模型类即实体),新增两个 Repository,Store 类公开 API 不变 → 控制器/服务层零改动。

---

## 四、文件改动清单

### ls-quickstart

**删除(本地模式残留,只保留与 ds-system 联动相关代码):**

| 路径 | 内容 |
|---|---|
| `app/data/`(5 文件) | 演示数据(订单/用户/售后/工单/审计) |
| `app/models/`(5 文件) | 本地领域模型(OutUserContext 迁至 out/schemas.py) |
| `app/tools/`(5 文件) | 本地工具实现(工具已全部迁 ds-system MCP) |
| `app/rag/`(4 文件) | 本地 TF-IDF 检索(已迁 ds-system) |
| `app/auth/`(5 文件) | 本地 JWT 登录(鉴权归 ds-system) |
| `app/routers/`(4 文件) | 本地 REST(agent/audit/order) |
| `app/static/` | 本地前端单页(前端归 ds-system) |
| `app/agent/service.py` | 本地模式 agent 服务 |
| `app/core/security.py` | 本地密码哈希(仅 auth/data 用) |
| `app/middleware/logging.py` | 本地审计中间件(写内存 AuditStore) |
| `app/middleware/tool_cache.py` | 本地工具缓存(缓存归 ds-system ToolExecutor) |
| `app/middleware/user_context.py` | 本地用户查询注入 |
| `tests/` 19 个本地模式测试 | test_step1~7 / test_audit / test_ec_service / test_order_admin / test_tool_cache / test_tool_timeout / test_tool_call_repair / test_desensitize_e2e / test_stream(_v3) / test_concurrency_smoke / test_recursion_guard |
| 根目录垃圾 | `_*.txt`(11 个)、`_cleanup_scratch.py`、`_run_all_tests.py`、`_memory_entry.md`、`tests_e2e_hitl.py`、`module/`、`logs/` |

**保留并修改:**

| 文件 | 改动 |
|---|---|
| `app/agent/checkpoints.py` | **新增**:CheckpointManager(AsyncSqliteSaver 单例,setup/close) |
| `app/agent/prompts.py` | **新增**:SUPERVISOR_PROMPT / QUERY_PROMPT / SHIPPING_PROMPT |
| `app/agent/subagents.py` | **新增**:工具分组常量 + split_tools_for_role |
| `app/agent/supervisor.py` | **新增**:SupervisorBundle / build_supervisor_bundle / 3 个 delegation tools / return_thread_id |
| `app/agent/registry.py` | **新增**:bundle 缓存(本地单例 + out 按 user/session,transport 身份失效重建) |
| `app/agent/state.py` | 新增 SupervisorState(仅文档语义,字段继承) |
| `app/agent/agent.py` | build_agent 支持 `checkpointer=None`(无状态子 agent);UserContext → OutUserContext |
| `app/agent/prompt.py` | 保留(Return Agent 全功能提示词 + build_system_prompt,回归依赖) |
| `app/middleware/system_prompt.py` | 泛化:接受 prompt_builder 可调用(各 Agent 用各自提示词) |
| `app/middleware/__init__.py` | 导出裁剪为 5 个在用的中间件 |
| `app/out/schemas.py` | 迁入 OutUserContext |
| `app/out/service.py` | **重写**:SupervisorBundle 缓存 / 分层审计 thread_id / HITL 检测与 resume 改打 Return Agent |
| `app/out/audit.py` | OutModelAuditMiddleware 增加 `layer` 参数(thread_id 分层) |
| `app/out/router.py` | import 修正;逻辑不变 |
| `app/main.py` | 删除本地路由/静态页;增加 lifespan(CheckpointManager 启停) |
| `app/config.py` | 新增 `agent_checkpoint_db_path`(默认 ./data/langgraph_checkpoints.sqlite) |
| `evals/test_stream_and_trace.py` `evals/runner.py` | OutUserContext import 修正 |
| `tests/test_human_review.py` | **重写**:stub 工具替代已删本地模块 |
| `evals/test_supervisor_routing.py` | **新增**:路由 / 查询退货隔离 / HITL 期间查询不阻塞 |
| `evals/test_checkpoint_restart_resume.py` | **新增**:SQLite 持久化 + 模拟重启恢复 |

### ds-system

| 文件 | 改动 |
|---|---|
| `model/ReviewNotification.java` | 加 @Entity/@Table/@Id/@Enumerated |
| `model/User.java` | 加 @Entity/@Table/@Id/@Enumerated |
| `data/ReviewNotificationRepository.java` | **新增**:JPA 仓储 + `transitionIfPending` / `claimTimeoutIfPending` 原子更新(@Modifying @Query,单赢家) |
| `data/UserRepository.java` | **新增**:existsByUsername / countByRole / findByUsername |
| `data/ReviewNotificationStore.java` | ConcurrentHashMap → Repository,公开 API 不变 |
| `data/UserStore.java` | ConcurrentHashMap → Repository,公开 API 不变,seed 改 count==0 播种 |
| `application.yml` | 无需改(H2 ddl-auto: update 自动建表) |

---

## 五、具体实现逻辑

### 1. CheckpointManager(app/agent/checkpoints.py)

```python
class CheckpointManager:
    def __init__(self, db_path: str): ...
    async def start(self):  # aiosqlite.connect + AsyncSqliteSaver(conn) + await saver.setup()
    async def close(self):  # 关连接
    @property
    def saver(self) -> AsyncSqliteSaver
```

- 不长期使用 `from_conn_string()`(退出上下文会关连接);
- Supervisor 与 Return Agent 共用同一 saver 实例;Query/Shipping 不传 checkpointer;
- `main.py` lifespan:startup `await mgr.start()`,shutdown `await mgr.close()`。

### 2. Delegation tool(app/agent/supervisor.py)

```python
def _make_delegate_return(bundle, ...):
    async def delegate_return_workflow(query: str, runtime: ToolRuntime) -> str:
        user = runtime.context                      # OutUserContext
        session_id = runtime.state.get("session_id", "default")
        cfg = {"configurable": {"thread_id": return_thread_id(user.user_id, session_id)},
               "recursion_limit": settings.agent_recursion_limit}
        # ① 已有挂起审核(审核期用户又问 / 重启后恢复):直接回报等待,不动图
        if find_pending_review(await bundle.return_agent.aget_state(cfg)) is not None:
            return _REVIEW_WAITING_TEXT
        # ② 正常发起:Return Agent 有状态,多轮退货流程在其内部延续
        result = await bundle.return_agent.ainvoke(
            {"messages": [{"role": "user", "content": query}], "session_id": session_id},
            cfg, context=user)
        # ③ 触发高价审核:子图暂停,工具返回等待文本(不向上 interrupt)
        if find_review_interrupt((result or {}).get("__interrupt__")) is not None:
            return _REVIEW_WAITING_TEXT
        return _last_text(result)
    return tool(...)(delegate_return_workflow)
```

Query/Shipping 的 delegation 同构,但子 Agent 无 checkpointer、每次全新 `ainvoke`。

### 3. Service 层 HITL 检测(app/out/service.py)

```python
async def astream(...):
    bundle = await self.ensure_bundle(user, session_id, trace_id)
    async for event in supervisor_stream:      # 现有逻辑,过滤摘要
        yield event
    # 收尾:Return Agent 是否挂起人工审核?
    if bundle.return_agent is not None:
        pending = await pending_review_payload(bundle.return_agent, return_cfg, user)
        if pending is not None:
            yield {"type": "interrupt", "payload": pending}

async def resume(...):
    bundle = await self.ensure_bundle(user, session_id, trace_id)
    return await resume_review(bundle.return_agent, return_cfg, decision, context=user)
```

`human_reviewer.py` / `review_gate.py` **零改动**——恢复驱动与门控谓词原样复用,只是作用对象从"唯一 agent"变成"Return Agent"。

### 4. 审计分层(app/out/audit.py)

`OutModelAuditMiddleware(client, layer="supervisor"|"return"|"query"|"shipping")`:
thread_id = `{user_id}:{session_id}` + (`:{layer}` if layer != "supervisor")。
全部层都记录(不漏日志);审计详情页按 traceId 已能聚合全链路,列表可按 thread_id 后缀过滤"只看面向用户的模型调用"。

### 5. ds-system 持久化

- `ReviewNotificationStore.create` 幂等键:`findByOrderIdAndStatus(orderId, PENDING)`;
- `decide`/`claimTimeout` 改 `@Modifying @Query` 原子 UPDATE(`where id=? and status=PENDING`),返回 0 → ReviewStateException(单赢家语义不变);
- `revertToPending`/`markResult` 走 save;
- ID 生成:启动时载入现有最大数字后缀,`AtomicInteger` 递增(RN2026xxxx 格式不变);
- `UserStore` 同构改造:seed 改 `repository.count()==0` 时播种;nextUserId 取 max+1;existsUsername/countAdmins 走派生查询。

---

## 六、兼容与回归矩阵

| 场景 | 期望 |
|---|---|
| 查订单/物流/订单列表 | Supervisor → Query Agent,功能与现在一致 |
| 天气/发货运费 | Supervisor → Shipping Agent(独立) |
| 完整退货(确认→规则→原因→提交) | Supervisor → Return Agent,流程与现在一致 |
| 高价退货 HITL(approve/reject/timeout) | interrupt 事件载荷字段不变;ds-system 待办/恢复链路不变 |
| **HITL 审核期间用户发查询** | 正常回答(Supervisor 未暂停)—— 新增能力 |
| 普通用户(无退货工具) | 退货诉求 → 引导转人工;MCP 工具 6 个不变 |
| 多轮摘要 | Supervisor/Return Agent 各自摘要,前端不泄漏摘要正文 |
| traceId 多轮 | 不串号(transport 身份失效重建逻辑保留) |
| **双服务重启后 resume** | SQLite checkpoint + H2 待办 → 断点继续 |
| 模型审计 | 全层记录 + thread_id 分层 |

---

## 七、实施顺序

1. 清理(删本地模式代码,修 import,验证 `import app.main` 通过)
2. checkpoints.py + config + main lifespan
3. supervisor 架构(prompts/subagents/supervisor/registry/state/agent.py/system_prompt 泛化)
4. out/service.py + out/audit.py 重写
5. ds-system 待办/用户持久化(编译通过)
6. 回归测试(重写 test_human_review + 2 个新 evals + 跑全部保留用例)
7. 交付:两端服务重启冒烟(需 LLM key 与双服务在线,由用户执行或协助)

---

## 八、实施记录(2026-11-05,已完成)

与 v1 设计的偏差与补充(以代码为准):

- **`registry` 未单独建文件**:delegation tools 直接内联在 `supervisor.py` 的
  `_build_delegation_tools(bundle)`(闭包绑定,比注册表更防串号);`return_thread_id`
  同在 supervisor.py,纯函数。
- **审计层名**:supervisor(无后缀)/ `:return` / `:query` / `:shipping` 四层,
  与 v1 的"三层 + supervisor"一致;layer 参数在 `OutModelAuditMiddleware.__init__`。
- **提示词适配坑(必修)**:`SystemPromptMiddleware` 按 `(user_id, role)` 两参调
  `prompt_builder`,而 `build_system_prompt` 是三参 `(user_id, current_time, role)`
  (current_time 必须保持第二位,旧测试按位置传)。二者之间加了
  `app/agent/prompt.py:system_prompt_builder` 两参适配器;直接传原函数会把 role
  塞进 current_time,`strftime` 直接崩(role 为空串时更隐蔽:不炸但永远按 admin)。
- **ds-system Store 注解**:UserStore/ReviewNotificationStore 保持 `@Component`
  (非 `@Repository`)——避免 `PersistenceExceptionTranslationInterceptor` 把业务
  异常转成 500,与既有 Store 约定一致。
- **测试结果(全绿)**:
  - tests/test_human_review.py 重写(supervisor 架构版,stub 工具 + stub 审计
    client + ScriptedModel 按 system prompt 特征词识别图层):75/75
  - evals/test_supervisor_routing.py(新增):34/34 —— 路由三类诉求 / 审核期查询
    不阻塞且不重跑子图 / 普通用户退货引导 / thread_id 分层 / 无状态组装
  - evals/test_checkpoint_restart_resume.py(新增):19/19 —— 临时 SQLite 落盘验证
    + 模拟重启(关 manager 丢进程内状态):resume 跨重启恢复落单、pending 检测跨
    重启有效、Supervisor 多轮记忆保留
  - 保留回归:test_user_admin 49/49、test_mcp_protocol 8/8、test_m5_e2e 11/11
    (真实 LLM:查询/归属拒绝/多轮退货落单+状态联动/四层审计/静态页)、test_m5_sse
    通过、stream_and_trace / stream_summary_filter / summarization_trigger /
    order_amount / integration_order_amount 全过
  - 共享 fixtures:`evals/_stub_fixtures.py`
- **两处测试断言随持久化架构调整**(非缺陷):
  - test_user_admin 的"新用户 ID 2001 起"改为"纯数字且大于种子 2000"(H2 文件库
    会累积历史用户,ID 取 max+1 会超过 2001);
  - e2e 请求超时 30s → 120s(supervisor 链路冷启动 + MCP 建连 + 多轮 LLM 偶发超 30s)。
- **数据卫生**:M5 e2e 会把 bob 的 ORD20240010 置为"退货中",跑完需管理员
  PUT 还原(既有惯例,同 ORD20240001)。
- **修了一个编译事故**:User.java 的 JPA 注解曾只落注解没落 import 与类级
  `@Entity/@Table`,导致 clean package 失败;补齐 jakarta.persistence 六件套后
  66 个源文件编译通过。

---

## 九、长期记忆改造(2026-10-15,Python 出口层)

> Java 侧(状态机 / 枚举 / 管理页 / 事件回调)见 `改造设计方案.md` 同名章节。
> 本章只记 **ls-quickstart** 侧的落地口径。

### 9.1 定稿决策(开工前确认)

| 编号 | 决策 |
|---|---|
| 天气域 | 不用中英映射:`WeatherTool` 假数据改中文城市名(16 城),`home_city` 中文原样当 `address` 传给 `get_weather` |
| 存储 | 写入全部在 ls-quickstart,自研 SQLite KV(不继承 `BaseStore`);ds-system 只经 FastAPI 批量接口**查**,页面纠错写入也转发到 Python |
| 售后单 | 删「已退款」;`待审核 → 审核通过` / `待审核 → 已拒绝` 皆终态;`hasPending` 继续拦占用态 |
| 记忆事件 | 仅「审核通过」计入 `_stats`(含 VIP 建单即 APPROVED),已拒绝 / 待审核不写,按 `application_no` 幂等 |
| 原因四值 | `七天无理由 / 质量问题 / 发错货 / 尺码不合适`;`_stats` 与 `default_reason` 只用标准值,旧「破损」→ 质量问题、「不喜欢(无理由)」→ 七天无理由 |
| (c) 声明识别 | 纯正则 + 中文城市词典,固定句式才写;会话内 ≥2 城直接跳过不写 |
| (d) 新鲜度 | `_ts` 超 **1 天**复问一次;不答 / 答非所问则**不续期、不改值、本次不自动套用旧值**;`_hits` / `_stats` 在页面展示 |
| (e) 回归 | 5 条必测用 stub,不调真 LLM |
| (f) 纠错 | 写 `weather._src=admin_fix` 并记审计 |
| (g) | 忽略图 2 截断行 |
| **resume** | `/resume`(高价退货人工审核恢复)是独立方法,**不挂记忆读写**;中间件只需在 resume ctx 上字段可缺省(`getattr` 容错) |

**回显契约**:预填确认 + pending 槽 + `wrap_tool_call` 强制覆写 `reason`。
pending 槽存的是**回显里的原样值**(不依赖模型实际吐了什么),中间件无条件覆写
`submit_return_application` 的 `reason`,所以「用户看到的回显值 == 售后单 reason」天然成立。

### 9.2 新增模块 `app/memo/`

| 文件 | 职责 |
|---|---|
| `profile.py` | profile 结构 / 默认值 / 归一化 / 四值原因 / `parse_ts` / `cap_counted`;补充实现字段 `_counted`(幂等)、`_miss_streak`(降格)、`_pending_notices`(异步播报) |
| `store.py` | `MemoStore`:SQLite + WAL + `threading.Lock` + 版本号乐观锁;`aget/aput/adelete/alist_prefix/update_with_retry`,异步用 `asyncio.to_thread` 包装 |
| `pending.py` | 待确认槽(短 TTL) / 会话城市噪声(独立 KV,不被 checkpointer 摘要污染) / `is_confirm`·`is_deny` 纯正则 |
| `weather_rules.py` | 声明识别 / 多城噪声 / 翻转确认(`city_flip`) / 1 天新鲜度复问(`city_renew`) / 中文城市词典 |
| `return_rules.py` | 终态事件 / 幂等 / 升格(`total>=3 且 top/total>=0.6`) / 连偏 2 次降格 / 预填回显 |
| `__init__.py` | 常用符号 re-export |

`app/config.py` 新增 `memo_db_path` / `memo_city_ttl_seconds=86400` /
`memo_pending_ttl_seconds=1800` / `memo_promote_min_total=3` /
`memo_promote_min_ratio=0.6` / `memo_demote_miss_streak=2`。

### 9.3 接线

- `OutUserContext` 加 6 个纯可序列化字段(`session_id` / `memo_home_city` /
  `memo_default_reason` / `memo_pending_reason` / `memo_prompt_lines` / `memo_round`),
  每轮新建、**不进 checkpointer state**;`/resume` 缺省。
- `MemoToolGuardMiddleware` 注册在 **Query / Shipping / Return 三个子 Agent 最内层**,
  Supervisor 不注册(它只做路由,注入业务记忆会诱导它替子 Agent 编答案)。
  同步 / 异步钩子成对实现(项目已踩过 `awrap_*` 抛 `NotImplementedError` 的坑)。
- `OutAgentService`:`_compute_memo()` 是纯函数(天气先、退货后,共享 pending 槽但只认
  各自 `kind`);`_memo_before()` 入口 **1 次 load** 填 ctx,`_memo_after()` 出口合并
  `_hits` **最多 1 次 aput**(版本冲突放弃 profile 写入,宁漏勿错);`run()` / `astream()`
  用 `try/finally` 包裹。**resume 不调用这两个方法**。
- 三个 FastAPI 接口(`app/out/router.py`,仅服务间令牌):
  `GET /memo/all`、`POST /memo/return-event`、`PUT /memo/{user_id}`;
  纠错只允许改 `home_city` / `default_reason` 或 `clear`,其余字段只读。
- 提示词(`app/agent/prompt.py` / `prompts.py`):原因四值、中文城市、售后单话术去
  「已退款」。

### 9.4 回归结果(2026-10-15)

| 测试 | 结果 |
|---|---|
| `tests/test_long_term_memory.py`(新增) | **67 通过 / 0 失败**,5 条必测全过 |
| `tests/test_human_review.py` | 77 / 0 |
| `tests/test_stream_tool_args.py` | 14 / 0 |
| `test_user_admin.py` / `test_mcp_protocol.py` | HTTP 联调测试,需 ds-system:8080 在线;按约定未擅自重启服务,待补跑 |

5 条必测覆盖:① 北京/上海/深圳多城噪声不写(含会话隔离) ② 杭州翻转确认 +
中文 `address` stub ③ 连退 2 次不升格、第 3 次播报 ④ 已升格连偏 2 次撤
(保留 `_stats` 与 `default_reason` 字段值) ⑤ 预填确认 reason 恒等(含改口不覆写)。
附加:1 天新鲜度复问 / 不答不续期不改值 / 已拒绝·待审核不写 / 按单号幂等 /
resume ctx 缺省时中间件零副作用 / 两域 pending 槽互不消费。

> **易误判的边界**:管理页纠错设 `default_reason` 时会同时写 `_promoted_at`
> (即时升格)。因此「纠错后连着两单选了别的原因」会立刻触发**降格**播报,
> 这不是 bug —— 空 profile 连退 2 次不升格的场景只发生在从未升格过的用户上。
> 冒烟脚本用独立用户验证三接口时曾把两种场景混用,已按实际口径修正断言。

