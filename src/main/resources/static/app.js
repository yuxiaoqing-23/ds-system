/* 前端逻辑(与 ls-quickstart/app/static/app.js 的接口契约一致):
 * - 未登录:首页(落地页)可直接浏览,右下角小机器人常驻可见;
 *   用户首次"问系统"(点击小机器人)时自动进入登录页(整页,非弹窗),
 *   登录成功后显示顶部栏与聊天面板;登录页可「返回首页」;
 * - 顶部栏可切换六个视图:首页 / 订单管理 / 售后单管理 / 审计日志查询 /
 *   用户管理 / 人工审核;
 *   订单管理支持按用户ID、订单状态筛选,可编辑订单状态与购买人,
 *   管理员可「新增订单」(商品/物流下拉来自 /api/orders/options);
 *   用户管理新增会员等级(VIP)展示与编辑,顶栏同步显示当前会员等级;
 *   售后单管理支持按购买人ID筛选;审计页支持按用户ID、工具名称筛选;
 *   人工审核(仅管理员):高价退货待办列表,通过/拒绝 → 智能体恢复执行;
 *   审计详情中 JSON 字段(模型输入/工具输入/工具输出)渲染为可折叠 JSON 树;
 * - 对话走 SSE 流式接口 /api/agent/chat/stream,逐段渲染(打字机效果);
 *   高价退货触发 interrupt 事件 → 聊天内转"审核中"并轮询"我的审核",
 *   管理员处理完(通过/拒绝/超时)自动把最终回复带回聊天。
 */
(() => {
  const TOKEN_KEY = "access_token";
  const USER_KEY = "current_user";
  const SESSION_KEY = "session_id";

  const $ = (id) => document.getElementById(id);
  const loginView = $("loginView");
  const fab = $("fab"), chatPanel = $("chatPanel"), closeBtn = $("closeBtn");
  const loginError = $("loginError"), messages = $("messages"), msgInput = $("msgInput");

  const getToken = () => localStorage.getItem(TOKEN_KEY);
  const setSession = (sid) => localStorage.setItem(SESSION_KEY, sid);
  const authHeaders = () => ({ Authorization: `Bearer ${getToken()}` });

  /* ---------- 当前登录用户与角色 ----------
   * 角色来自登录响应(/api/auth/login 与 /me 均返回 role=admin|user):
   * - admin:全部功能(用户管理入口、订单/售后编辑按钮、智能体全部工具);
   * - user:页面只读(编辑按钮不渲染,后端写接口也有 403 兜底)。
   * 前端门控只为体验,真正的权限校验在服务端(@RequireAdmin / 工具权限矩阵)。
   */
  const currentUser = () => {
    try { return JSON.parse(localStorage.getItem(USER_KEY) || "{}"); }
    catch { return {}; }
  };
  const isAdmin = () => currentUser().role === "admin";

  /* ---------- 工具函数 ---------- */
  function esc(s) {
    return String(s ?? "").replace(/[&<>"']/g, (c) => (
      { "&": "&amp;", "<": "&lt;", ">": "&gt;", '"': "&quot;", "'": "&#39;" }[c]
    ));
  }
  function fmtTime(iso) {
    const d = new Date(iso);
    if (Number.isNaN(d.getTime())) return esc(iso);
    const p = (n) => String(n).padStart(2, "0");
    return `${d.getFullYear()}-${p(d.getMonth() + 1)}-${p(d.getDate())} ${p(d.getHours())}:${p(d.getMinutes())}:${p(d.getSeconds())}`;
  }
  function pre(text) {
    return `<pre>${esc(text || "—")}</pre>`;
  }
  /* ---------- JSON 树(审计详情用):标准缩进 + 键值着色 + 每层可折叠 ----------
   * model_input / tool_input / tool_output 后端存的是紧凑 JSON 字符串,
   * 原样 <pre> 展示是一长条难读;这里解析成树:
   * - 标准缩进,键/字符串/数字/布尔/null 分色,叶子行带逗号(贴近标准 pretty JSON);
   * - 每个对象/数组节点一个折叠开关(▾/▸),并支持全部展开/全部折叠;
   * - 字符串值本身是 JSON(如 tool_calls 的 args 被序列化成串)时按嵌套树渲染;
   * - 非 JSON 文本(纯文本/被截断的 JSON 串)自动回退 <pre> 原样展示。
   */
  function tryParseJson(text) {
    if (typeof text !== "string") return { ok: false };
    const t = text.trim();
    if (!t || (t[0] !== "{" && t[0] !== "[")) return { ok: false };
    try { return { ok: true, value: JSON.parse(t) }; }
    catch { return { ok: false }; }
  }
  function jsonScalarSpan(v) {
    if (v === null) return '<span class="json-null">null</span>';
    if (typeof v === "number") return `<span class="json-num">${esc(String(v))}</span>`;
    if (typeof v === "boolean") return `<span class="json-bool">${v}</span>`;
    const nested = tryParseJson(v);
    if (nested.ok) return jsonEntryHtml(nested.value, "", true);
    return `<span class="json-str">"${esc(String(v))}"</span>`;
  }
  function jsonEntryHtml(value, keyHtml, isLast) {
    const comma = isLast ? "" : '<span class="json-comma">,</span>';
    const isObj = value !== null && typeof value === "object";
    if (!isObj) {
      return `<div class="json-line json-leaf">${keyHtml}${jsonScalarSpan(value)}${comma}</div>`;
    }
    const isArr = Array.isArray(value);
    const entries = isArr ? value.map((x, i) => [String(i), x]) : Object.entries(value);
    const open = isArr ? "[" : "{", close = isArr ? "]" : "}";
    const count = isArr ? `${entries.length} 项` : `${entries.length} 键`;
    const children = entries
      .map(([k, x], i) => {
        // 数组项带灰色索引前缀(0: 1: ...),与对象键区分;
        // 没有索引时数组内容会像"凭空多出来的对象",难看出归属
        const keyPart = isArr
          ? `<span class="json-index">${esc(k)}:</span> `
          : `<span class="json-key">"${esc(k)}"</span>: `;
        return jsonEntryHtml(x, keyPart, i === entries.length - 1);
      })
      .join("");
    return (
      `<div class="json-node">` +
        `<div class="json-line json-head">` +
          `<button type="button" class="json-toggle" title="折叠/展开">▾</button>` +
          `${keyHtml}<span class="json-bracket">${open}</span>` +
          `<span class="json-count">${count}</span>` +
        `</div>` +
        `<div class="json-children">${children}</div>` +
        `<div class="json-line json-close"><span class="json-bracket">${close}</span>${comma}</div>` +
      `</div>`
    );
  }
  function renderJsonTree(text) {
    if (!text || !String(text).trim()) return pre(text);
    const parsed = tryParseJson(text);
    if (!parsed.ok) return pre(text);
    return (
      `<div class="json-view">` +
        `<div class="json-toolbar">` +
          `<span class="json-title">JSON</span>` +
          `<button type="button" class="json-act" data-act="expand">全部展开</button>` +
          `<button type="button" class="json-act" data-act="collapse">全部折叠</button>` +
        `</div>` +
        `<div class="json-body">${jsonEntryHtml(parsed.value, "", true)}</div>` +
      `</div>`
    );
  }
  function usageText(tu) {
    if (!tu) return "—";
    return `输入 ${tu.prompt_tokens ?? "—"} / 输出 ${tu.completion_tokens ?? "—"} / 合计 ${tu.total_tokens ?? "—"} tokens`;
  }
  function money(n) {
    return `¥${Number(n || 0).toFixed(2)}`;
  }

  /* 订单状态徽章(7 态);售后单状态复用同一套配色 */
  const STATUS_CLASS = {
    "待付款": "st-pending-payment",
    "待发货": "st-pending-shipment",
    "已发货": "st-shipped",
    "运输中": "st-in-transit",
    "派送中": "st-out-for-delivery",
    "待收货": "st-awaiting-receipt",
    "已签收": "st-delivered",
    "待审核": "st-pending-payment",
    "审核通过": "st-shipped",
    "已拒绝": "fail",
    "已通过": "ok",
    "已超时": "st-timeout",
  };
  function statusBadge(status) {
    return `<span class="badge ${STATUS_CLASS[status] || ""}">${esc(status)}</span>`;
  }

  /* ---------- 登录态视图 ---------- */
  const VIEWS = ["home", "orders", "returns", "audit", "users", "reviews", "stats", "memo"];
  const NAV_IDS = { home: "navHome", orders: "navOrders", returns: "navReturns", audit: "navAudit", users: "navUsers", reviews: "navReviews", stats: "navStats", memo: "navMemo" };
  const SECTION_IDS = { home: "landingView", orders: "ordersView", returns: "returnsView", audit: "auditView", users: "usersView", reviews: "reviewsView", stats: "statsView", memo: "memoView" };

  /* 未登录时收起顶栏/聊天面板,重置导航高亮(登录页与首页共用) */
  function _resetChrome() {
    document.body.classList.remove("logged-in");
    chatPanel.classList.add("hidden");
    $("topbar").classList.add("hidden");
    for (const v of VIEWS) {
      $(SECTION_IDS[v]).classList.add("hidden");
      $(NAV_IDS[v]).classList.remove("active");
    }
    $("navHome").classList.add("active");
  }

  /* 登录页:整页展示(非弹窗),未登录用户点击小机器人后进入 */
  function showLogin() {
    _resetChrome();
    loginView.classList.remove("hidden");
    $("landingView").classList.add("hidden");
    fab.classList.add("hidden"); // 登录页不浮助手图标
  }

  /* 首页(落地页):未登录可直接浏览,小机器人常驻可点 */
  function showLanding() {
    _resetChrome();
    loginView.classList.add("hidden");
    $("landingView").classList.remove("hidden");
    fab.classList.remove("hidden");
  }

  function showAssistant(user) {
    document.body.classList.add("logged-in");
    loginView.classList.add("hidden");
    fab.classList.remove("hidden");
    $("topbar").classList.remove("hidden");
    $("topUserName").innerHTML = `<b>${esc(user.user_name)}</b> (${esc(user.user_id)})`;
    $("userName").textContent = `${user.user_name}(${user.user_id})`;
    // 角色徽标 + 用户管理/人工审核入口门控(普通用户看不到入口;后端同样 403 兜底)
    const roleBadge = $("topUserRole");
    roleBadge.textContent = user.role_label || (user.role === "admin" ? "管理员" : "普通用户");
    roleBadge.className = `badge ${user.role === "admin" ? "role-admin" : "role-user"}`;
    // 会员等级徽标(普通用户/黄金会员/钻石会员/黑金会员);老登录态无该字段时按普通用户
    const vipBadge = $("topUserVip");
    const vip = user.vip_level || "normal";
    vipBadge.textContent = user.vip_label || "普通用户";
    vipBadge.className = `badge vip-${vip}`;
    vipBadge.classList.remove("hidden");
    // 「新增订单」是写操作:与订单编辑按钮同口径,仅管理员可见(后端 @RequireAdmin 兜底)
    $("orderAddBtn").classList.toggle("hidden", user.role !== "admin");
    $("navUsers").classList.toggle("hidden", user.role !== "admin");
    $("navReviews").classList.toggle("hidden", user.role !== "admin");
    $("navStats").classList.toggle("hidden", user.role !== "admin");
    $("navMemo").classList.toggle("hidden", user.role !== "admin");
    // 审计页 traceId 列 / 搜索框:仅管理员可见(普通用户按用户ID/工具名筛选即可)
    $("filterTraceId").classList.toggle("hidden", user.role !== "admin");
    $("auditTraceTh").classList.toggle("hidden", user.role !== "admin");
    switchView("home");
    if (!messages.children.length) {
      const tip = user.role === "admin"
        ? "可以问我:天气、发货运费/VIP、订单物流,也可以引导退货。"
        : "作为普通用户,我可以帮你查:天气、发货运费/VIP、订单物流。";
      addMsg(`你好 ${user.user_name},我是智能助手。${tip}`, "sys");
    }
  }

  /* ---------- 视图切换:首页 / 订单管理 / 售后单管理 / 审计日志查询 / 用户管理 ---------- */
  function switchView(view) {
    for (const v of VIEWS) {
      $(SECTION_IDS[v]).classList.toggle("hidden", v !== view);
      $(NAV_IDS[v]).classList.toggle("active", v === view);
    }
    if (view === "orders") {
      loadOrderOptions().then(loadOrders);
    } else if (view === "returns") {
      loadReturnOptions().then(loadReturns);
    } else if (view === "audit") {
      auditState.page = 1;
      loadAuditTools().then(loadAuditLogs);
    } else if (view === "users") {
      loadUsers();
    } else if (view === "reviews") {
      loadReviews();
    } else if (view === "stats") {
      loadStats();
    } else if (view === "memo") {
      loadMemos();
    }
    // reviews 视图:每 10 秒自动刷新;离开即停
    refreshReviewsTimer(view === "reviews");
  }

  /* ---------- 悬浮面板开关 ---------- */
  fab.addEventListener("click", () => {
    // 未登录:用户首次"问系统"→ 自动进入登录页(整页)
    if (!getToken()) { showLogin(); return; }
    chatPanel.classList.toggle("hidden");
    if (!chatPanel.classList.contains("hidden")) msgInput.focus();
  });
  closeBtn.addEventListener("click", () => chatPanel.classList.add("hidden"));

  function addMsg(text, who) {
    const div = document.createElement("div");
    div.className = `msg ${who}`;
    div.textContent = text;
    messages.appendChild(div);
    messages.scrollTop = messages.scrollHeight;
    return div;
  }

  /* ---------- 登录 ---------- */
  async function login() {
    const username = $("username").value.trim();
    const password = $("password").value;
    loginError.textContent = "";
    if (!username || !password) {
      loginError.textContent = "请输入用户名和密码";
      return;
    }
    try {
      const resp = await fetch("/api/auth/login", {
        method: "POST",
        headers: { "Content-Type": "application/json" },
        body: JSON.stringify({ username, password }),
      });
      if (!resp.ok) {
        const data = await resp.json().catch(() => ({}));
        loginError.textContent = data.detail || `登录失败(${resp.status})`;
        return;
      }
      const data = await resp.json();
      localStorage.setItem(TOKEN_KEY, data.access_token);
      localStorage.setItem(USER_KEY, JSON.stringify({
        user_id: data.user_id,
        user_name: data.username,
        role: data.role,
        role_label: data.role_label,
        vip_level: data.vip_level,
        vip_label: data.vip_label,
      }));
      // 每次登录生成新 session_id(记忆按 user_id:session_id 隔离)
      setSession(`s_${Date.now()}_${Math.random().toString(36).slice(2, 8)}`);
      showAssistant({
        user_id: data.user_id,
        user_name: data.username,
        role: data.role,
        role_label: data.role_label,
        vip_level: data.vip_level,
        vip_label: data.vip_label,
      });
      chatPanel.classList.remove("hidden");
    } catch (e) {
      loginError.textContent = `网络错误:${e.message}`;
    }
  }

  function enterChat() {
    const user = JSON.parse(localStorage.getItem(USER_KEY) || "{}");
    if (!getToken() || !user.user_id) {
      // 未登录:首页可直接浏览;点小机器人时再进登录页
      showLanding();
      return;
    }
    if (!localStorage.getItem(SESSION_KEY)) {
      setSession(`s_${Date.now()}_${Math.random().toString(36).slice(2, 8)}`);
    }
    showAssistant(user);
  }

  /* ---------- 聊天(SSE 流式) ---------- */
  /* 高价退货人工审核(顾客侧):收到 interrupt 事件后轮询"我的审核",
   * 管理员处理完(通过/拒绝/超时)把最终回复带回聊天。 */
  const reviewPoll = { timer: null, notificationId: "" };

  function stopReviewPoll() {
    if (reviewPoll.timer) {
      clearInterval(reviewPoll.timer);
      reviewPoll.timer = null;
      reviewPoll.notificationId = "";
    }
  }

  function startReviewPoll(notificationId) {
    if (!notificationId || reviewPoll.notificationId === notificationId) return;
    stopReviewPoll();
    reviewPoll.notificationId = notificationId;
    const poll = async () => {
      try {
        const resp = await fetch("/api/review-notifications/mine", { headers: authHeaders() });
        if (resp.status === 401) { stopReviewPoll(); logout(); return; }
        if (!resp.ok) return;
        const data = await resp.json();
        const item = (data.items || []).find((i) => i.id === notificationId);
        if (item && item.status !== "待审核" && item.result_text) {
          stopReviewPoll();
          addMsg(item.result_text, "ai");
        }
      } catch { /* 网络抖动:下轮再试 */ }
    };
    reviewPoll.timer = setInterval(poll, 5000);
    poll();
  }

  async function send() {
    const text = msgInput.value.trim();
    if (!text) return;
    addMsg(text, "user");
    msgInput.value = "";

    const bubble = addMsg("", "ai");
    bubble.classList.add("streaming"); // 打字光标
    let acc = "";
    let failed = false;
    let interruptEvent = null;

    try {
      const resp = await fetch("/api/agent/chat/stream", {
        method: "POST",
        headers: {
          "Content-Type": "application/json",
          ...authHeaders(),
        },
        body: JSON.stringify({ message: text, session_id: localStorage.getItem(SESSION_KEY) }),
      });

      if (resp.status === 401) {
        bubble.remove();
        addMsg("登录已过期,请重新登录。", "sys");
        logout();
        return;
      }
      if (!resp.ok || !resp.body) {
        const data = await resp.json().catch(() => ({}));
        bubble.textContent = data.detail || `请求失败(${resp.status})`;
        bubble.classList.remove("streaming");
        return;
      }

      // 手动解析 SSE:EventSource 不支持 POST,只能用 fetch + ReadableStream
      const reader = resp.body.getReader();
      const decoder = new TextDecoder("utf-8");
      let buf = "";
      for (;;) {
        const { done, value } = await reader.read();
        if (done) break;
        buf += decoder.decode(value, { stream: true });
        // SSE 以空行分隔事件;逐行取 data: 负载
        let idx;
        while ((idx = buf.indexOf("\n\n")) >= 0) {
          const rawEvent = buf.slice(0, idx);
          buf = buf.slice(idx + 2);
          for (const line of rawEvent.split("\n")) {
            if (!line.startsWith("data:")) continue;
            const payload = line.slice(5).trim();
            if (payload === "[DONE]") continue;
            try {
              const obj = JSON.parse(payload);
              if (obj.reset) {
                // Supervisor 架构下一轮会有多次模型输出(转交寒暄 / 子 Agent
                // 输出 / 最终转达)。后端每开启一个新流发一次 reset,这里清空
                // 已累积文本,气泡里最终只留 Supervisor 的最终回复,不再打印两遍。
                acc = "";
                bubble.textContent = "";
              }
              if (obj.delta) {
                acc += obj.delta;
                bubble.textContent = acc;
                messages.scrollTop = messages.scrollHeight;
              }
              if (obj.interrupt) {
                // 高价退货人工审核挂起:记住事件,流结束后转"审核中"并开始轮询
                interruptEvent = obj.interrupt;
              }
              if (obj.error) {
                acc += (acc ? "\n" : "") + `⚠️ ${obj.error}`;
                bubble.textContent = acc;
                failed = true;
              }
            } catch { /* 半包/心跳行,忽略 */ }
          }
        }
      }
    } catch (e) {
      bubble.textContent = `网络错误:${e.message}`;
      failed = true;
    } finally {
      bubble.classList.remove("streaming");
      if (interruptEvent) {
        // 只有「本轮新触发」审核才把气泡替换成审核提示。
        // 后端旧实现在审核挂起期间每轮都补发 interrupt(含查天气/查订单),
        // 会把模型的正常回复整段覆盖掉;这里做前端兜底:遗留事件只静默轮询。
        if (interruptEvent.newly_triggered === true) {
          const amount = interruptEvent.refund_amount;
          bubble.textContent = `⏳ 您的退货申请已提交,退款金额较大(¥${Number(amount || 0).toFixed(2)}),需人工审核。审核结果会尽快告知您,请稍候。`;
        }
        startReviewPoll(interruptEvent.notification_id);
      } else if (!acc && !failed) {
        bubble.textContent = "（模型未回复,请重试或换个说法～）";
      }
    }
  }

  function logout() {
    localStorage.clear();
    messages.innerHTML = "";
    stopReviewPoll();
    showLogin(); // 退出登录 → 登录页(与首次进入一致)
  }

  /* ---------- 订单管理 ---------- */
  const ordersState = { userId: "", status: "", items: [], products: [], logistics: [] };

  async function loadOrderOptions() {
    try {
      const resp = await fetch("/api/orders/options", { headers: authHeaders() });
      if (resp.status === 401) { logout(); return; }
      if (!resp.ok) return;
      const data = await resp.json();
      // 筛选下拉:保留当前选中值
      const keep = ordersState.status;
      const sel = $("orderFilterStatus");
      sel.innerHTML = '<option value="">全部状态</option>';
      for (const s of data.statuses || []) {
        const opt = document.createElement("option");
        opt.value = s;
        opt.textContent = s;
        sel.appendChild(opt);
      }
      sel.value = keep;
      // 编辑弹层:订单状态下拉(单选当前值)
      const es = $("editOrderStatus");
      es.innerHTML = "";
      for (const s of data.statuses || []) {
        const opt = document.createElement("option");
        opt.value = s;
        opt.textContent = s;
        es.appendChild(opt);
      }
      // 编辑弹层:购买人下拉(后端要求必须是已存在用户)
      const eb = $("editOrderBuyerId");
      eb.innerHTML = "";
      for (const b of data.buyers || []) {
        const opt = document.createElement("option");
        opt.value = b.user_id;
        opt.textContent = `${b.user_name}(${b.user_id})`;
        eb.appendChild(opt);
      }

      // ---- 新增订单弹层:四个下拉全部来自 /api/orders/options ----
      ordersState.products = data.products || [];
      ordersState.logistics = data.logistics || [];
      const cb = $("createOrderBuyerId");
      cb.innerHTML = "";
      for (const b of data.buyers || []) {
        const opt = document.createElement("option");
        opt.value = b.user_id;
        opt.textContent = `${b.user_name}(${b.user_id})`;
        cb.appendChild(opt);
      }
      const cp = $("createOrderProductId");
      cp.innerHTML = "";
      for (const p of ordersState.products) {
        const opt = document.createElement("option");
        opt.value = p.product_id;
        opt.textContent = `${p.product_name}(¥${Number(p.unit_price).toFixed(2)})`;
        cp.appendChild(opt);
      }
      const cl = $("createOrderLogisticsId");
      cl.innerHTML = "";
      for (const l of ordersState.logistics) {
        const opt = document.createElement("option");
        opt.value = l.logistics_id;
        opt.textContent = `${l.carrier} ${l.tracking_no}`;
        cl.appendChild(opt);
      }
      const cs = $("createOrderStatus");
      cs.innerHTML = "";
      for (const s of data.statuses || []) {
        const opt = document.createElement("option");
        opt.value = s;
        opt.textContent = s;
        cs.appendChild(opt);
      }
      cs.value = "待付款";
      syncCreateOrderPreview();
    } catch { /* 选项加载失败不阻塞列表 */ }
  }

  /* 新增订单:选商品/物流时带出单价与物流详情(只读,后端仍按 ID 反查为准) */
  function syncCreateOrderPreview() {
    const p = ordersState.products.find((x) => x.product_id === $("createOrderProductId").value);
    $("createOrderUnitPrice").value = p ? `¥${Number(p.unit_price).toFixed(2)}` : "";
    const l = ordersState.logistics.find((x) => x.logistics_id === $("createOrderLogisticsId").value);
    $("createOrderLogisticsInfo").value = l ? l.logistics_info : "";
  }

  /* 新增订单弹层 */
  function openOrderCreate() {
    if (!isAdmin()) return;
    $("orderCreateError").textContent = "";
    $("createOrderQuantity").value = "1";
    $("createOrderRecipient").value = "";
    $("createOrderStatus").value = "待付款";
    syncCreateOrderPreview();
    $("orderCreateMask").classList.remove("hidden");
  }

  function closeOrderCreate() {
    $("orderCreateMask").classList.add("hidden");
  }

  async function saveOrderCreate() {
    const quantity = parseInt($("createOrderQuantity").value, 10);
    if (!Number.isFinite(quantity) || quantity < 1) {
      $("orderCreateError").textContent = "商品数量必须 ≥ 1";
      return;
    }
    const body = {
      buyer_id: $("createOrderBuyerId").value,
      product_id: $("createOrderProductId").value,
      logistics_id: $("createOrderLogisticsId").value,
      quantity,
      status: $("createOrderStatus").value,
    };
    const recipient = $("createOrderRecipient").value.trim();
    if (recipient) body.recipient = recipient;
    try {
      const resp = await fetch("/api/orders", {
        method: "POST",
        headers: { "Content-Type": "application/json", ...authHeaders() },
        body: JSON.stringify(body),
      });
      if (resp.status === 401) { logout(); return; }
      if (!resp.ok) {
        const data = await resp.json().catch(() => ({}));
        $("orderCreateError").textContent = data.detail || `创建失败(${resp.status})`;
        return;
      }
      const created = await resp.json();
      closeOrderCreate();
      // 清空筛选,保证新订单(创建时间最新)一定出现在列表首行
      $("orderFilterUserId").value = "";
      $("orderFilterStatus").value = "";
      ordersState.userId = "";
      ordersState.status = "";
      await loadOrders();
      $("orderCreateError").textContent = "";
      addMsg(`订单 ${created.order_no} 已创建(${created.product_name}),可在订单管理页查看。`, "sys");
    } catch (e) {
      $("orderCreateError").textContent = `网络错误:${e.message}`;
    }
  }

  async function loadOrders() {
    const params = new URLSearchParams();
    if (ordersState.userId) params.set("user_id", ordersState.userId);
    if (ordersState.status) params.set("status", ordersState.status);
    try {
      const resp = await fetch(`/api/orders?${params.toString()}`, { headers: authHeaders() });
      if (resp.status === 401) { logout(); return; }
      if (!resp.ok) {
        $("ordersTbody").innerHTML = '<tr><td colspan="10" class="empty">加载失败,请稍后重试</td></tr>';
        return;
      }
      const data = await resp.json();
      ordersState.items = data.items;
      renderOrdersTable(data.items);
      $("ordersTotal").textContent = `共 ${data.total} 单`;
    } catch (e) {
      $("ordersTbody").innerHTML = `<tr><td colspan="10" class="empty">网络错误:${esc(e.message)}</td></tr>`;
    }
  }

  function renderOrdersTable(items) {
    const tbody = $("ordersTbody");
    tbody.innerHTML = "";
    if (!items.length) {
      tbody.innerHTML = '<tr><td colspan="10" class="empty">暂无订单</td></tr>';
      return;
    }
    for (const it of items) {
      const tr = document.createElement("tr");
      // 产品表合并后:一件商品对应一个订单,商品字段直接摊平在订单上
      const goods = it.product_name
        ? `${esc(it.product_name)} ×${it.quantity ?? 1}`
        : "—";
      tr.innerHTML = `
        <td>${esc(it.order_no)}</td>
        <td>${esc(it.buyer_id)}</td>
        <td>${esc(it.buyer_name)}</td>
        <td>${esc(it.recipient)}</td>
        <td>${statusBadge(it.status)}</td>
        <td>${money(it.total_amount)}</td>
        <td>${fmtTime(it.created_at)}</td>
        <td class="wrap">${goods}</td>
        <td class="wrap">${esc(it.logistics_info)}</td>
        <td>${isAdmin()
          ? `<button class="btn small" data-edit="${esc(it.order_no)}">编辑</button>`
          : '<span class="text-dim">只读</span>'}</td>`;
      tbody.appendChild(tr);
    }
  }

  /* 订单编辑弹层:数据取自当前已加载列表(loadOrders 时缓存) */
  function openOrderEdit(orderNo) {
    const order = ordersState.items.find((o) => o.order_no === orderNo);
    if (!order) return;
    $("orderEditError").textContent = "";
    $("editOrderNo").value = order.order_no;
    $("editOrderStatus").value = order.status;
    $("editOrderBuyerId").value = order.buyer_id;
    $("editOrderBuyerName").value = order.buyer_name;
    // 商品信息(产品表合并后内联在订单上)
    $("editOrderProductName").value = order.product_name || "";
    $("editOrderQuantity").value = order.quantity ?? 1;
    $("editOrderUnitPrice").value = order.unit_price ?? 0;
    $("orderEditMask").classList.remove("hidden");
  }

  function closeOrderEdit() {
    $("orderEditMask").classList.add("hidden");
  }

  async function saveOrderEdit() {
    const orderNo = $("editOrderNo").value;
    const body = {
      status: $("editOrderStatus").value,
      buyer_id: $("editOrderBuyerId").value,
    };
    const name = $("editOrderBuyerName").value.trim();
    if (name) body.buyer_name = name; // 留空则后端取用户表用户名
    // 商品信息(产品表合并后内联在订单上;仅传有值的字段)
    const productName = $("editOrderProductName").value.trim();
    if (productName) body.product_name = productName;
    const quantity = parseInt($("editOrderQuantity").value, 10);
    if (Number.isFinite(quantity) && quantity >= 1) body.quantity = quantity;
    const unitPrice = parseFloat($("editOrderUnitPrice").value);
    if (Number.isFinite(unitPrice) && unitPrice >= 0) body.unit_price = unitPrice;
    try {
      const resp = await fetch(`/api/orders/${encodeURIComponent(orderNo)}`, {
        method: "PUT",
        headers: { "Content-Type": "application/json", ...authHeaders() },
        body: JSON.stringify(body),
      });
      if (resp.status === 401) { logout(); return; }
      if (!resp.ok) {
        const data = await resp.json().catch(() => ({}));
        $("orderEditError").textContent = data.detail || `保存失败(${resp.status})`;
        return;
      }
      closeOrderEdit();
      loadOrders(); // 保存后刷新列表(后端已失效该订单工具缓存)
    } catch (e) {
      $("orderEditError").textContent = `网络错误:${e.message}`;
    }
  }

  /* ---------- 售后单管理 ---------- */
  const returnsState = { buyerId: "", items: [] };

  async function loadReturnOptions() {
    try {
      const resp = await fetch("/api/returns/options", { headers: authHeaders() });
      if (resp.status === 401) { logout(); return; }
      if (!resp.ok) return;
      const data = await resp.json();
      const sel = $("editReturnStatus");
      sel.innerHTML = "";
      for (const s of data.statuses || []) {
        const opt = document.createElement("option");
        opt.value = s;
        opt.textContent = s;
        sel.appendChild(opt);
      }
    } catch { /* 选项加载失败不阻塞列表 */ }
  }

  async function loadReturns() {
    const params = new URLSearchParams();
    if (returnsState.buyerId) params.set("buyer_id", returnsState.buyerId);
    try {
      const resp = await fetch(`/api/returns?${params.toString()}`, { headers: authHeaders() });
      if (resp.status === 401) { logout(); return; }
      if (!resp.ok) {
        $("returnsTbody").innerHTML = '<tr><td colspan="11" class="empty">加载失败,请稍后重试</td></tr>';
        return;
      }
      const data = await resp.json();
      returnsState.items = data.items;
      renderReturnsTable(data.items);
      $("returnsTotal").textContent = `共 ${data.total} 单`;
    } catch (e) {
      $("returnsTbody").innerHTML = `<tr><td colspan="11" class="empty">网络错误:${esc(e.message)}</td></tr>`;
    }
  }

  function renderReturnsTable(items) {
    const tbody = $("returnsTbody");
    tbody.innerHTML = "";
    if (!items.length) {
      tbody.innerHTML = '<tr><td colspan="11" class="empty">暂无售后单</td></tr>';
      return;
    }
    for (const it of items) {
      const tr = document.createElement("tr");
      tr.innerHTML = `
        <td>${esc(it.application_no)}</td>
        <td>${esc(it.order_no)}</td>
        <td>${esc(it.buyer_id)}</td>
        <td>${esc(it.item_id)}</td>
        <td class="wrap">${esc(it.product_name)}</td>
        <td>${esc(it.reason)}</td>
        <td>${esc(it.refund_method)}</td>
        <td>${money(it.refund_amount)}</td>
        <td>${statusBadge(it.status)}</td>
        <td>${fmtTime(it.created_at)}</td>
        <td>${isAdmin()
          ? `<button class="btn small" data-return-edit="${esc(it.application_no)}">审核</button>`
          : '<span class="text-dim">只读</span>'}</td>`;
      tbody.appendChild(tr);
    }
  }

  /* 售后单审核弹层:数据取自当前已加载列表(loadReturns 时缓存) */
  function openReturnEdit(applicationNo) {
    const app = returnsState.items.find((a) => a.application_no === applicationNo);
    if (!app) return;
    $("returnEditError").textContent = "";
    $("editReturnNo").value = app.application_no;
    $("editReturnOrderNo").value = app.order_no;
    $("editReturnStatus").value = app.status;
    $("returnEditMask").classList.remove("hidden");
  }

  function closeReturnEdit() {
    $("returnEditMask").classList.add("hidden");
  }

  async function saveReturnEdit() {
    const applicationNo = $("editReturnNo").value;
    const body = { status: $("editReturnStatus").value };
    try {
      const resp = await fetch(`/api/returns/${encodeURIComponent(applicationNo)}`, {
        method: "PUT",
        headers: { "Content-Type": "application/json", ...authHeaders() },
        body: JSON.stringify(body),
      });
      if (resp.status === 401) { logout(); return; }
      if (!resp.ok) {
        const data = await resp.json().catch(() => ({}));
        $("returnEditError").textContent = data.detail || `保存失败(${resp.status})`;
        return;
      }
      closeReturnEdit();
      loadReturns(); // 保存后刷新列表
    } catch (e) {
      $("returnEditError").textContent = `网络错误:${e.message}`;
    }
  }

  /* ---------- 审计模块 ---------- */
  const auditState = { page: 1, pageSize: 10, total: 0, userId: "", toolName: "", traceId: "" };

  async function loadAuditTools() {
    try {
      const resp = await fetch("/api/audit/tools", { headers: authHeaders() });
      if (resp.status === 401) { logout(); return; }
      if (!resp.ok) return;
      const data = await resp.json();
      const sel = $("filterTool");
      const keep = auditState.toolName;
      sel.innerHTML = '<option value="">全部工具</option>';
      for (const t of data.tools || []) {
        const opt = document.createElement("option");
        opt.value = t;
        opt.textContent = t;
        sel.appendChild(opt);
      }
      sel.value = keep;
    } catch { /* 工具下拉加载失败不阻塞列表 */ }
  }

  async function loadAuditLogs() {
    const params = new URLSearchParams({
      page: auditState.page,
      page_size: auditState.pageSize,
    });
    if (auditState.userId) params.set("user_id", auditState.userId);
    if (auditState.toolName) params.set("tool_name", auditState.toolName);
    if (isAdmin() && auditState.traceId) params.set("trace_id", auditState.traceId);
    try {
      const resp = await fetch(`/api/audit/logs?${params.toString()}`, { headers: authHeaders() });
      if (resp.status === 401) { logout(); return; }
      if (!resp.ok) {
        $("auditTbody").innerHTML = `<tr><td colspan="${isAdmin() ? 7 : 6}" class="empty">加载失败,请稍后重试</td></tr>`;
        return;
      }
      const data = await resp.json();
      auditState.total = data.total;
      renderAuditTable(data.items);
      const pages = Math.max(1, Math.ceil(data.total / data.page_size));
      $("pageInfo").textContent = `第 ${data.page} / ${pages} 页(共 ${data.total} 条)`;
      $("prevPage").disabled = data.page <= 1;
      $("nextPage").disabled = data.page >= pages;
    } catch (e) {
      $("auditTbody").innerHTML = `<tr><td colspan="${isAdmin() ? 7 : 6}" class="empty">网络错误:${esc(e.message)}</td></tr>`;
    }
  }

  function renderAuditTable(items) {
    const tbody = $("auditTbody");
    const showTrace = isAdmin();
    tbody.innerHTML = "";
    if (!items.length) {
      tbody.innerHTML = `<tr><td colspan="${showTrace ? 7 : 6}" class="empty">暂无审计记录</td></tr>`;
      return;
    }
    for (const it of items) {
      const tr = document.createElement("tr");
      const failed = it.status !== "success";
      const traceCell = showTrace ? `<td class="trace-cell" title="${esc(it.trace_id)}">${esc(it.trace_id)}</td>` : "";
      tr.innerHTML = `
        <td>${esc(it.user_name)}</td>
        <td>${esc(it.user_id)}</td>
        <td>${it.event_type === "model" ? "模型调用" : "工具调用"}</td>
        <td>${fmtTime(it.operation_time)}</td>
        <td>${failed ? '<span class="badge fail">失败</span>' : '<span class="badge ok">成功</span>'}</td>
        ${traceCell}
        <td><button class="btn small" data-id="${esc(it.id)}">查看</button></td>`;
      tbody.appendChild(tr);
    }
  }

  /* 详情规则:
   * - 模型成功:输入 / 输出 / token 用量
   * - 工具成功:工具名称 / 输入 / 输出
   * - 模型失败:token 用量(通常为空→"—") / 失败信息
   * - 工具失败:工具名称 / 失败信息
   */
  function renderDetail(d) {
    const isModel = d.event_type === "model";
    const ok = d.status === "success";
    const rows = [];
    rows.push(["类型", isModel ? "模型调用" : "工具调用"]);
    rows.push(["用户", `${esc(d.user_name)}(${esc(d.user_id)})`]);
    rows.push(["操作时间", fmtTime(d.operation_time)]);
    rows.push(["状态", ok ? '✅ <span style="color:var(--ok)">成功</span>' : '❌ <span style="color:var(--fail)">失败</span>']);
    if (d.thread_id) rows.push(["会话 thread_id", esc(d.thread_id)]);
    if (isAdmin()) {
      if (d.trace_id) rows.push(["链路 TraceId", `<span class="trace-cell">${esc(d.trace_id)}</span>`]);
      if (d.latency_ms != null) rows.push(["调用耗时", `${esc(d.latency_ms)} ms`]);
    }
    if (ok) {
      if (isModel) {
        rows.push(["模型输入", renderJsonTree(d.model_input)]);
        rows.push(["模型输出", pre(d.model_output)]);
        rows.push(["Token 用量", esc(usageText(d.token_usage))]);
      } else {
        rows.push(["工具名称", `<b>${esc(d.tool_name || "—")}</b>`]);
        rows.push(["工具输入", renderJsonTree(d.tool_input)]);
        rows.push(["工具输出", renderJsonTree(d.tool_output)]);
      }
    } else if (isModel) {
      rows.push(["Token 用量", esc(usageText(d.token_usage))]);
      rows.push(["失败信息", pre(d.error_message)]);
    } else {
      rows.push(["工具名称", `<b>${esc(d.tool_name || "—")}</b>`]);
      rows.push(["失败信息", pre(d.error_message)]);
    }
    $("detailBody").innerHTML = rows
      .map(([k, v]) => `<div class="detail-row"><div class="detail-key">${k}</div><div class="detail-val">${v}</div></div>`)
      .join("");
    $("detailMask").classList.remove("hidden");
  }

  /* ---------- 统计看板(仅管理员;后端 /api/audit/stats 同样 403 兜底) ---------- */
  // 复用同一 DOM 上的图表实例:重复 init 会触发 ECharts
  // "There is a chart instance already initialized on the dom" 警告并残留旧实例
  function statsChart(id) {
    const dom = $(id);
    if (!dom) return null;
    // 容器不可见时宽高为 0,ECharts 会画出空白图——先确保容器有尺寸
    if (!dom.clientHeight) {
      dom.style.height = "300px";
    }
    let chart = echarts.getInstanceByDom(dom);
    if (!chart) {
      chart = echarts.init(dom);
    } else {
      chart.resize();
    }
    return chart;
  }

  function renderStatsCharts(data) {
    if (typeof echarts === "undefined") {
      console.warn("[统计] echarts 未加载,无法渲染图表");
      return;
    }
    // 1. 每日 Token 消耗趋势(折线)
    const trend = (data.daily_token_trend || []).map((d) => [d.date, d.total_tokens]);
    statsChart("chartTokenTrend").setOption({
      tooltip: { trigger: "axis" },
      grid: { left: 60, right: 24, top: 24, bottom: 62 },
      xAxis: {
        type: "category",
        data: trend.map((t) => t[0]),
        // 日期标签旋转 45°,底部留足空间避免被裁成 "…6-10-30"
        axisLabel: { rotate: 45, hideOverlap: false, margin: 12 },
      },
      yAxis: { type: "value", name: "Tokens", nameGap: 12 },
      series: [{
        type: "line", smooth: true,
        data: trend.map((t) => t[1]),
        areaStyle: {},
        // 只有一天数据时也要看得见点(否则折线图看起来像空白)
        showSymbol: true, symbolSize: 7,
      }],
    });

    // 2. 用户 Token 消耗排名(横向柱状 Top20)
    const rank = (data.user_token_ranking || []).slice().reverse();
    statsChart("chartUserRank").setOption({
      tooltip: { trigger: "axis", axisPointer: { type: "shadow" } },
      // 左侧留足宽度放 "用户名(user_id)" 标签,避免被截断;
      // 右侧留足宽度放 x 轴名称 "Tokens",避免被裁成 "Token"
      grid: { left: 140, right: 70, top: 24, bottom: 34 },
      xAxis: { type: "value", name: "Tokens", nameGap: 12 },
      yAxis: {
        type: "category",
        data: rank.map((u) => `${u.user_name}(${u.user_id})`),
        axisLabel: { width: 130, overflow: "truncate" },
      },
      series: [{ type: "bar", data: rank.map((u) => u.total_tokens) }],
    });

    // 3. 模型调用延迟 P50 / P95 / P99(指标卡 + 柱)
    const lat = data.model_latency || {};
    const latNames = ["P50", "P95", "P99"];
    const latVals = [lat.p50, lat.p95, lat.p99];
    statsChart("chartLatency").setOption({
      tooltip: { trigger: "axis", axisPointer: { type: "shadow" } },
      grid: { left: 62, right: 24, top: 30, bottom: 34 },
      xAxis: { type: "category", data: latNames },
      yAxis: { type: "value", name: "ms", nameGap: 12 },
      series: [{ type: "bar", data: latVals.map((v) => v == null ? 0 : v),
        itemStyle: { color: "#e67e22" }, label: { show: true, position: "top" } }],
    });

    // 4. 工具调用成功率(环形)
    const rate = data.tool_success_rate || {};
    const ok = rate.success || 0;
    const fail = rate.failed || 0;
    statsChart("chartToolRate").setOption({
      tooltip: { trigger: "item", formatter: "{b}: {c} ({d}%)" },
      legend: { bottom: 0 },
      series: [{
        type: "pie", radius: ["45%", "70%"],
        data: [
          { name: "成功", value: ok, itemStyle: { color: "#27ae60" } },
          { name: "失败", value: fail, itemStyle: { color: "#e74c3c" } },
        ],
        label: { formatter: `{b}\n{c} ({d}%)` },
      }],
    });
  }

  async function loadStats() {
    if (!isAdmin()) return;
    try {
      const days = $("statsDays").value || "30";
      const resp = await fetch(`/api/audit/stats?days=${encodeURIComponent(days)}`, { headers: authHeaders() });
      if (resp.status === 401) { logout(); return; }
      if (resp.status === 403) {
        alert("无权访问:仅管理员可查看统计看板");
        return;
      }
      if (!resp.ok) {
        alert(`统计加载失败(${resp.status})`);
        return;
      }
      const data = await resp.json();
      renderStatsCharts(data);
    } catch (e) {
      console.error("[统计] 加载失败", e);
    }
  }

  /* ---------- 用户管理(仅管理员;普通用户入口不可见,后端 /api/users 整体 403 兜底) ---------- */
  const usersState = { items: [] };

  async function loadUsers() {
    try {
      const resp = await fetch("/api/users", { headers: authHeaders() });
      if (resp.status === 401) { logout(); return; }
      if (resp.status === 403) {
        $("usersTbody").innerHTML = '<tr><td colspan="8" class="empty">无权访问:仅管理员可以管理用户</td></tr>';
        $("usersTotal").textContent = "";
        return;
      }
      if (!resp.ok) {
        $("usersTbody").innerHTML = '<tr><td colspan="8" class="empty">加载失败,请稍后重试</td></tr>';
        return;
      }
      const data = await resp.json();
      usersState.items = data.items;
      renderUsersTable(data.items);
      $("usersTotal").textContent = `共 ${data.total} 个用户`;
    } catch (e) {
      $("usersTbody").innerHTML = `<tr><td colspan="8" class="empty">网络错误:${esc(e.message)}</td></tr>`;
    }
  }

  function renderUsersTable(items) {
    const tbody = $("usersTbody");
    tbody.innerHTML = "";
    if (!items.length) {
      tbody.innerHTML = '<tr><td colspan="8" class="empty">暂无用户</td></tr>';
      return;
    }
    const me = currentUser();
    for (const it of items) {
      const tr = document.createElement("tr");
      const roleCls = it.role === "admin" ? "role-admin" : "role-user";
      const isSelf = it.user_id === me.user_id;
      tr.innerHTML = `
        <td>${esc(it.user_id)}</td>
        <td>${esc(it.username)}${isSelf ? ' <span class="badge role-admin">当前登录</span>' : ""}</td>
        <td><span class="badge ${roleCls}">${esc(it.role_label || it.role)}</span></td>
        <td><span class="badge vip-${esc(it.vip_level || "normal")}">${esc(it.vip_label || "普通用户")}</span></td>
        <td>${esc(it.email || "—")}</td>
        <td>${esc(it.phone || "—")}</td>
        <td>${fmtTime(it.created_at)}</td>
        <td>
          <button class="btn small" data-user-edit="${esc(it.user_id)}">编辑</button>
          <button class="btn small ghost" data-user-del="${esc(it.user_id)}">删除</button>
        </td>`;
      tbody.appendChild(tr);
    }
  }

  /* 用户编辑弹层:userId 为空 → 新建(用户名可填);非空 → 编辑(用户名/ID 锁定) */
  function openUserEdit(userId) {
    $("userEditError").textContent = "";
    const creating = !userId;
    const user = creating ? null : usersState.items.find((u) => u.user_id === userId);
    if (!creating && !user) return;
    $("userEditTitle").textContent = creating ? "新增用户" : `编辑用户:${user.username}`;
    $("userIdField").classList.toggle("hidden", creating); // 新建时没有 ID
    $("editUserId").value = creating ? "" : user.user_id;
    $("editUserUsername").value = creating ? "" : user.username;
    $("editUserUsername").readOnly = !creating;
    $("editUserPassword").value = "";
    $("userPwdLabel").textContent = creating ? "密码(至少 6 位)" : "密码(留空则不修改)";
    // 联系方式是脱敏值:要改就填新值整体替换(看不到原值,属既定隐私约定)
    $("editUserEmail").value = "";
    $("editUserPhone").value = "";
    $("editUserRole").value = creating ? "user" : (user.role || "user");
    $("editUserVip").value = creating ? "normal" : (user.vip_level || "normal");
    $("userEditMask").classList.remove("hidden");
  }

  function closeUserEdit() {
    $("userEditMask").classList.add("hidden");
  }

  async function saveUserEdit() {
    const userId = $("editUserId").value.trim();
    const creating = !userId;
    const username = $("editUserUsername").value.trim();
    const password = $("editUserPassword").value;
    const email = $("editUserEmail").value.trim();
    const phone = $("editUserPhone").value.trim();
    const role = $("editUserRole").value;
    const vip = $("editUserVip").value;

    if (creating && !username) { $("userEditError").textContent = "请输入用户名"; return; }
    if (password && password.length < 6) { $("userEditError").textContent = "密码至少 6 位"; return; }
    if (creating && !password) { $("userEditError").textContent = "请设置初始密码(至少 6 位)"; return; }

    const body = creating
      ? { username, password, email, phone, role, vip }
      : { email, phone, role, vip };
    if (!creating && password) body.password = password;

    try {
      const resp = await fetch(creating ? "/api/users" : `/api/users/${encodeURIComponent(userId)}`, {
        method: creating ? "POST" : "PUT",
        headers: { "Content-Type": "application/json", ...authHeaders() },
        body: JSON.stringify(body),
      });
      if (resp.status === 401) { logout(); return; }
      if (!resp.ok) {
        const data = await resp.json().catch(() => ({}));
        $("userEditError").textContent = data.detail || `保存失败(${resp.status})`;
        return;
      }
      const saved = await resp.json();
      closeUserEdit();
      // 改的是自己的会员等级 → 同步顶栏徽标与本地登录态。
      // 后端退货工具每次请求都回查用户表取 vip,无需重新登录即生效。
      if (saved.user_id === currentUser().user_id) {
        const me = currentUser();
        me.vip_level = saved.vip_level;
        me.vip_label = saved.vip_label;
        localStorage.setItem(USER_KEY, JSON.stringify(me));
        const badge = $("topUserVip");
        badge.textContent = saved.vip_label || "普通用户";
        badge.className = `badge vip-${saved.vip_level || "normal"}`;
      }
      loadUsers();
    } catch (e) {
      $("userEditError").textContent = `网络错误:${e.message}`;
    }
  }

  async function deleteUser(userId) {
    const user = usersState.items.find((u) => u.user_id === userId);
    if (!user) return;
    if (!confirm(`确定删除用户 ${user.username}(${userId})?删除后不可恢复。`)) return;
    try {
      const resp = await fetch(`/api/users/${encodeURIComponent(userId)}`, {
        method: "DELETE",
        headers: authHeaders(),
      });
      if (resp.status === 401) { logout(); return; }
      if (!resp.ok) {
        const data = await resp.json().catch(() => ({}));
        alert(data.detail || `删除失败(${resp.status})`);
        return;
      }
      loadUsers();
    } catch (e) {
      alert(`网络错误:${e.message}`);
    }
  }

  /* ---------- 高价退货人工审核(异步方案,仅管理员) ----------
   * 顾客退货(金额 > 1 万)→ 智能体图内 interrupt → 落待办(本页面);
   * 管理员点通过/拒绝 → PUT /decision → 智能体恢复执行,最终回复回传顾客;
   * 30 分钟无人处理由服务端定时扫描自动超时兜底(本页面刷新即可看到)。
   * 每 10 秒自动刷新一次(仅 reviews 视图激活时)。
   */
  const reviewsState = { items: [], timer: null };

  async function loadReviews() {
    try {
      const resp = await fetch("/api/review-notifications", { headers: authHeaders() });
      if (resp.status === 401) { logout(); return; }
      if (resp.status === 403) {
        $("reviewsTbody").innerHTML = '<tr><td colspan="12" class="empty">无权访问:仅管理员可以处理人工审核</td></tr>';
        $("reviewsTotal").textContent = "";
        return;
      }
      if (!resp.ok) {
        $("reviewsTbody").innerHTML = '<tr><td colspan="12" class="empty">加载失败,请稍后重试</td></tr>';
        return;
      }
      const data = await resp.json();
      reviewsState.items = data.items;
      renderReviewsTable(data.items);
      $("reviewsTotal").textContent = `共 ${data.total} 条`;
    } catch (e) {
      $("reviewsTbody").innerHTML = `<tr><td colspan="12" class="empty">网络错误:${esc(e.message)}</td></tr>`;
    }
  }

  function renderReviewsTable(items) {
    const tbody = $("reviewsTbody");
    tbody.innerHTML = "";
    if (!items.length) {
      tbody.innerHTML = '<tr><td colspan="12" class="empty">暂无待办</td></tr>';
      return;
    }
    for (const it of items) {
      const tr = document.createElement("tr");
      const pending = it.status === "待审核";
      // 审核意见 / 处理后最终回复可能是一大段文字,铺在状态单元格里会把整行
      // 撑得很宽。改为状态徽章 + "详情"角标,完整内容放 title 悬浮查看。
      const details = [
        it.decision_remark ? `审核意见:${it.decision_remark}` : "",
        it.result_text ? `处理结果:${it.result_text}` : "",
      ].filter(Boolean).join("\n");
      const detailTitle = details
        ? ` title="${esc(details).replace(/\n/g, "&#10;")}"` : "";
      const detailHint = details
        ? '<span class="review-detail-hint" aria-label="悬浮查看审核详情">详情</span>' : "";
      tr.innerHTML = `
        <td>${esc(it.id)}</td>
        <td>${esc(it.order_id)}</td>
        <td class="wrap">${esc(it.product_name)}</td>
        <td>${money(it.refund_amount)}</td>
        <td>${money(it.threshold)}</td>
        <td>${esc(it.applicant_name || it.applicant_id)}</td>
        <td>${esc(it.return_reason)}</td>
        <td>${esc(it.refund_method)}</td>
        <td class="wrap">${esc(it.description)}</td>
        <td>${fmtTime(it.created_at)}</td>
        <td class="review-status"${detailTitle}>${statusBadge(it.status)}${detailHint}</td>
        <td>${pending
          ? `<button class="btn small primary" data-review-approve="${esc(it.id)}">通过</button>
             <button class="btn small ghost" data-review-reject="${esc(it.id)}">拒绝</button>`
          : '<span class="text-dim">已处理</span>'}</td>`;
      tbody.appendChild(tr);
    }
  }

  /* 管理员决策:approve/reject(拒绝建议填意见,会展示给顾客)。
   * 恢复执行要跑完整智能体链路(LLM+工具),给足超时。 */
  async function decideReview(id, approve) {
    const remark = prompt(
      approve ? "审核意见(可选,留空直接通过):" : "拒绝原因(将展示给顾客,可留空):") || "";
    const sel = approve ? "approve" : "reject";
    const btn = document.querySelector(`button[data-review-${sel}="${id}"]`);
    if (btn) btn.disabled = true;
    try {
      const resp = await fetch(`/api/review-notifications/${encodeURIComponent(id)}/decision`, {
        method: "PUT",
        headers: { "Content-Type": "application/json", ...authHeaders() },
        body: JSON.stringify({ decision: approve ? "approve" : "reject", remark }),
      });
      if (resp.status === 401) { logout(); return; }
      if (!resp.ok) {
        const data = await resp.json().catch(() => ({}));
        alert(data.detail || `操作失败(${resp.status})`);
        return;
      }
      const decided = await resp.json();
      // 不弹 alert(智能体回复已在表格"智能体回复"列展示);静默刷新即可
      loadReviews();
    } catch (e) {
      alert(`网络错误:${e.message}`);
    }
  }

  /* reviews 视图激活时每 10 秒自动刷新(待办可能被其他管理员处理/超时) */
  function refreshReviewsTimer(active) {
    if (reviewsState.timer) {
      clearInterval(reviewsState.timer);
      reviewsState.timer = null;
    }
    if (active) {
      reviewsState.timer = setInterval(loadReviews, 10000);
    }
  }

  /* ---------- 长期记忆(仅管理员;主本在 ls-quickstart,本页只读 + 纠错) ---------- */
  const memoState = { items: [], cityOptions: [], reasonOptions: [], currentUserId: "" };

  async function loadMemos() {
    const tbody = $("memoTbody");
    try {
      const resp = await fetch("/api/memos", { headers: authHeaders() });
      if (resp.status === 401) { logout(); return; }
      if (resp.status === 403) {
        tbody.innerHTML = '<tr><td colspan="11" class="empty">无权访问:仅管理员可以查看长期记忆</td></tr>';
        $("memoTotal").textContent = "";
        return;
      }
      if (!resp.ok) {
        const data = await resp.json().catch(() => ({}));
        tbody.innerHTML = `<tr><td colspan="11" class="empty">加载失败:${esc(data.detail || resp.status)}</td></tr>`;
        $("memoTotal").textContent = "";
        return;
      }
      const data = await resp.json();
      memoState.items = data.items || [];
      memoState.cityOptions = data.city_options || [];
      memoState.reasonOptions = data.reason_options || [];
      renderMemosTable(memoState.items);
      const configured = memoState.items.filter((it) => it.configured).length;
      $("memoTotal").textContent = `共 ${memoState.items.length} 个用户,${configured} 条已有记忆`;
    } catch (e) {
      tbody.innerHTML = `<tr><td colspan="11" class="empty">网络错误:${esc(e.message)}</td></tr>`;
    }
  }

  function memoStatsText(profile) {
    const stats = (profile && profile.return && profile.return._stats) || {};
    const keys = Object.keys(stats);
    return keys.length ? keys.map((k) => `${k}×${stats[k]}`).join("、") : "—";
  }

  function memoTime(iso) {
    return iso ? fmtTime(iso) : "—";
  }

  function renderMemosTable(items) {
    const tbody = $("memoTbody");
    tbody.innerHTML = "";
    if (!items.length) {
      tbody.innerHTML = '<tr><td colspan="11" class="empty">暂无用户</td></tr>';
      return;
    }
    for (const it of items) {
      const p = it.profile;
      const w = (p && p.weather) || {};
      const r = (p && p.return) || {};
      const tr = document.createElement("tr");
      tr.innerHTML = `
        <td>${esc(it.user_id)}</td>
        <td>${esc(it.username || "—")}</td>
        <td>${it.configured
          ? '<span class="badge ok">已配置</span>'
          : '<span class="badge">未配置</span>'}</td>
        <td>${esc(w.home_city || "—")}</td>
        <td>${esc(r.default_reason || "—")}</td>
        <td class="wrap">${esc(memoStatsText(p))}</td>
        <td>${p ? esc(String(w._hits ?? 0)) : "—"}</td>
        <td>${memoTime(w._ts)}</td>
        <td>${memoTime(r._promoted_at)}</td>
        <td>${it.configured ? esc(String(it.version)) : "—"}</td>
        <td><button class="btn small" data-memo-fix="${esc(it.user_id)}">纠错 / 详情</button></td>`;
      tbody.appendChild(tr);
    }
  }

  /** 下拉首项恒为「不设置 / 清空」(value=""),其余由后端选项填充。 */
  function fillMemoSelect(sel, options, current) {
    sel.innerHTML = "";
    const blank = document.createElement("option");
    blank.value = "";
    blank.textContent = "— 不设置 / 清空 —";
    sel.appendChild(blank);
    for (const opt of options) {
      const o = document.createElement("option");
      o.value = opt;
      o.textContent = opt;
      sel.appendChild(o);
    }
    sel.value = current && options.includes(current) ? current : "";
  }

  function openMemoFix(userId) {
    const it = memoState.items.find((x) => x.user_id === userId);
    if (!it) return;
    const p = it.profile;
    memoState.currentUserId = userId;
    $("memoFixUser").value = `${it.user_id} (${it.username || "—"})`;
    fillMemoSelect($("memoFixCity"), memoState.cityOptions,
      (p && p.weather && p.weather.home_city) || "");
    fillMemoSelect($("memoFixReason"), memoState.reasonOptions,
      (p && p.return && p.return.default_reason) || "");
    // 全部字段快照(观察区只读):未配置用户给一句说明而不是空 JSON
    $("memoFixReadonly").textContent = p
      ? JSON.stringify(p, null, 2)
      : "该用户还没有任何记忆(保存纠错项即创建一条新画像)。";
    $("memoFixError").textContent = "";
    $("memoFixMask").classList.remove("hidden");
  }

  function closeMemoFix() {
    $("memoFixMask").classList.add("hidden");
    memoState.currentUserId = "";
  }

  /** 纠错 / 清空共用 PUT;失败把后端 detail 显示在弹层里。 */
  async function putMemoFix(body) {
    const uid = memoState.currentUserId;
    if (!uid) return false;
    try {
      const resp = await fetch(`/api/memos/${encodeURIComponent(uid)}`, {
        method: "PUT",
        headers: { "Content-Type": "application/json", ...authHeaders() },
        body: JSON.stringify(body),
      });
      if (resp.status === 401) { logout(); return false; }
      if (!resp.ok) {
        const data = await resp.json().catch(() => ({}));
        $("memoFixError").textContent = data.detail || `保存失败(${resp.status})`;
        return false;
      }
      return true;
    } catch (e) {
      $("memoFixError").textContent = `网络错误:${e.message}`;
      return false;
    }
  }

  async function saveMemoFix() {
    const ok = await putMemoFix({
      home_city: $("memoFixCity").value,
      default_reason: $("memoFixReason").value,
    });
    if (ok) { closeMemoFix(); loadMemos(); }
  }

  async function clearMemoFix() {
    const uid = memoState.currentUserId;
    if (!window.confirm(`确定清空用户 ${uid} 的整条长期记忆吗?此操作不可撤销。`)) return;
    const ok = await putMemoFix({ clear: true });
    if (ok) { closeMemoFix(); loadMemos(); }
  }

  /* ---------- 事件绑定 ---------- */
  $("loginBtn").addEventListener("click", login);
  $("password").addEventListener("keydown", (e) => e.key === "Enter" && login());
  $("username").addEventListener("keydown", (e) => e.key === "Enter" && login());
  $("sendBtn").addEventListener("click", send);
  msgInput.addEventListener("keydown", (e) => e.key === "Enter" && send());
  $("logoutBtn").addEventListener("click", logout);

  $("navHome").addEventListener("click", () => switchView("home"));
  $("navOrders").addEventListener("click", () => switchView("orders"));
  $("navReturns").addEventListener("click", () => switchView("returns"));
  $("navAudit").addEventListener("click", () => switchView("audit"));
  $("navUsers").addEventListener("click", () => switchView("users"));
  $("navReviews").addEventListener("click", () => switchView("reviews"));
  $("navStats").addEventListener("click", () => switchView("stats"));
  $("navMemo").addEventListener("click", () => switchView("memo"));
  // 登录页:返回首页(不登录继续浏览落地页)
  $("loginBackBtn").addEventListener("click", showLanding);

  // 订单管理:筛选 / 重置 / 编辑
  $("orderFilterBtn").addEventListener("click", () => {
    ordersState.userId = $("orderFilterUserId").value.trim();
    ordersState.status = $("orderFilterStatus").value;
    loadOrders();
  });
  $("orderResetBtn").addEventListener("click", () => {
    $("orderFilterUserId").value = "";
    $("orderFilterStatus").value = "";
    ordersState.userId = "";
    ordersState.status = "";
    loadOrders();
  });
  // 新增订单:打开弹层 / 商品·物流联动 / 保存 / 关闭
  $("orderAddBtn").addEventListener("click", openOrderCreate);
  $("createOrderProductId").addEventListener("change", syncCreateOrderPreview);
  $("createOrderLogisticsId").addEventListener("change", syncCreateOrderPreview);
  $("orderCreateSave").addEventListener("click", saveOrderCreate);
  $("orderCreateCancel").addEventListener("click", closeOrderCreate);
  $("orderCreateClose").addEventListener("click", closeOrderCreate);
  $("orderCreateMask").addEventListener("click", (e) => {
    if (e.target === $("orderCreateMask")) closeOrderCreate();
  });
  $("ordersTbody").addEventListener("click", (e) => {
    const btn = e.target.closest("button[data-edit]");
    if (btn) openOrderEdit(btn.dataset.edit);
  });
  $("orderEditSave").addEventListener("click", saveOrderEdit);
  $("orderEditCancel").addEventListener("click", closeOrderEdit);
  $("orderEditClose").addEventListener("click", closeOrderEdit);
  $("orderEditMask").addEventListener("click", (e) => {
    if (e.target === $("orderEditMask")) closeOrderEdit();
  });

  // 售后单管理:筛选 / 重置 / 审核(编辑状态)
  $("returnFilterBtn").addEventListener("click", () => {
    returnsState.buyerId = $("returnFilterBuyer").value.trim();
    loadReturns();
  });
  $("returnResetBtn").addEventListener("click", () => {
    $("returnFilterBuyer").value = "";
    returnsState.buyerId = "";
    loadReturns();
  });
  $("returnsTbody").addEventListener("click", (e) => {
    const btn = e.target.closest("button[data-return-edit]");
    if (btn) openReturnEdit(btn.dataset.returnEdit);
  });
  $("returnEditSave").addEventListener("click", saveReturnEdit);
  $("returnEditCancel").addEventListener("click", closeReturnEdit);
  $("returnEditClose").addEventListener("click", closeReturnEdit);
  $("returnEditMask").addEventListener("click", (e) => {
    if (e.target === $("returnEditMask")) closeReturnEdit();
  });

  // 审计:筛选 / 重置 / 分页 / 详情
  $("filterBtn").addEventListener("click", () => {
    auditState.userId = $("filterUserId").value.trim();
    auditState.toolName = $("filterTool").value;
    auditState.traceId = $("filterTraceId").value.trim();
    auditState.page = 1;
    loadAuditLogs();
  });
  $("resetBtn").addEventListener("click", () => {
    $("filterUserId").value = "";
    $("filterTool").value = "";
    $("filterTraceId").value = "";
    auditState.userId = "";
    auditState.toolName = "";
    auditState.traceId = "";
    auditState.page = 1;
    loadAuditLogs();
  });
  $("prevPage").addEventListener("click", () => {
    if (auditState.page > 1) { auditState.page -= 1; loadAuditLogs(); }
  });
  $("nextPage").addEventListener("click", () => {
    auditState.page += 1;
    loadAuditLogs();
  });

  $("statsDays").addEventListener("change", () => loadStats());

  $("auditTbody").addEventListener("click", async (e) => {
    const btn = e.target.closest("button[data-id]");
    if (!btn) return;
    try {
      const resp = await fetch(`/api/audit/logs/${btn.dataset.id}`, { headers: authHeaders() });
      if (resp.status === 401) { logout(); return; }
      if (!resp.ok) {
        const data = await resp.json().catch(() => ({}));
        alert(data.detail || `获取详情失败(${resp.status})`);
        return;
      }
      renderDetail(await resp.json());
    } catch (err) {
      alert(`网络错误:${err.message}`);
    }
  });
  $("modalClose").addEventListener("click", () => $("detailMask").classList.add("hidden"));
  $("detailMask").addEventListener("click", (e) => {
    if (e.target === $("detailMask")) $("detailMask").classList.add("hidden");
  });

  // 用户管理:新增 / 编辑 / 删除 / 弹层开关
  $("userAddBtn").addEventListener("click", () => openUserEdit(null));
  $("userEditSave").addEventListener("click", saveUserEdit);
  $("userEditCancel").addEventListener("click", closeUserEdit);
  $("userEditClose").addEventListener("click", closeUserEdit);
  $("userEditMask").addEventListener("click", (e) => {
    if (e.target === $("userEditMask")) closeUserEdit();
  });
  $("usersTbody").addEventListener("click", (e) => {
    const editBtn = e.target.closest("button[data-user-edit]");
    if (editBtn) { openUserEdit(editBtn.dataset.userEdit); return; }
    const delBtn = e.target.closest("button[data-user-del]");
    if (delBtn) deleteUser(delBtn.dataset.userDel);
  });

  // 人工审核待办:通过 / 拒绝(事件委托,自动刷新后仍有效)
  $("reviewsTbody").addEventListener("click", (e) => {
    const approveBtn = e.target.closest("button[data-review-approve]");
    if (approveBtn) { decideReview(approveBtn.dataset.reviewApprove, true); return; }
    const rejectBtn = e.target.closest("button[data-review-reject]");
    if (rejectBtn) { decideReview(rejectBtn.dataset.reviewReject, false); }
  });

  /* JSON 树交互(事件委托):节点 ▾/▸ 折叠 + 全部展开/全部折叠 */
  $("detailBody").addEventListener("click", (e) => {
    const toggle = e.target.closest(".json-toggle");
    if (toggle) {
      const node = toggle.closest(".json-node");
      node.classList.toggle("collapsed");
      toggle.textContent = node.classList.contains("collapsed") ? "▸" : "▾";
      return;
    }
    const act = e.target.closest(".json-act");
    if (!act) return;
    const collapse = act.dataset.act === "collapse";
    act.closest(".json-view").querySelectorAll(".json-node").forEach((n) => {
      n.classList.toggle("collapsed", collapse);
      const t = n.querySelector(":scope > .json-line > .json-toggle");
      if (t) t.textContent = collapse ? "▸" : "▾";
    });
  });

  // 长期记忆:刷新 / 纠错 / 清空 / 弹层开关
  $("memoRefreshBtn").addEventListener("click", loadMemos);
  $("memoTbody").addEventListener("click", (e) => {
    const btn = e.target.closest("button[data-memo-fix]");
    if (btn) openMemoFix(btn.dataset.memoFix);
  });
  $("memoFixSave").addEventListener("click", saveMemoFix);
  $("memoFixClear").addEventListener("click", clearMemoFix);
  $("memoFixCancel").addEventListener("click", closeMemoFix);
  $("memoFixClose").addEventListener("click", closeMemoFix);
  $("memoFixMask").addEventListener("click", (e) => {
    if (e.target === $("memoFixMask")) closeMemoFix();
  });

  /* ---------- 启动:有 token 直接进入助手,没有则首页(点小机器人再进登录页) ---------- */
  enterChat();
})();
